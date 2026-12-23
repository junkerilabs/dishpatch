package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.notification.NotificationErrorCode;
import dev.manish.dishpatch.notification.domain.SmtpAccount;
import dev.manish.dishpatch.notification.domain.TenantMailSettings;
import dev.manish.dishpatch.notification.domain.TenantMailSettings.Credentials;
import dev.manish.dishpatch.notification.domain.TenantMailSettings.Sender;
import dev.manish.dishpatch.notification.domain.TenantMailSettings.Server;
import dev.manish.dishpatch.notification.infrastructure.TenantMailSettingsRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import jakarta.validation.Valid;
import java.util.Optional;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/**
 * Saves, shows and removes the current restaurant's SMTP account. Every method needs a bound
 * tenant. The password is encrypted before it is stored and is never shown back; an empty password
 * on save keeps the stored one only while the host, port, TLS mode and user name stay the same, so
 * a stored password is never sent to a changed server or account, or over a changed connection
 * (KAN-265). Saves and removals are audited, without the password or user name.
 */
@Service
@Validated
public class TenantMailSettingsService {

  private static final String TARGET = "tenant_mail_settings";

  private final TenantMailSettingsRepository repository;
  private final SecretCipher cipher;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param repository the tenant SMTP accounts
   * @param cipher encrypts and decrypts their passwords
   * @param events records saves and removals in the audit log
   */
  public TenantMailSettingsService(
      TenantMailSettingsRepository repository,
      SecretCipher cipher,
      ApplicationEventPublisher events) {
    this.repository = repository;
    this.cipher = cipher;
    this.events = events;
  }

  /**
   * Creates or replaces the current tenant's SMTP account.
   *
   * @param command the settings as entered
   * @return the saved settings, without the password
   * @throws DomainException with {@code MAIL_PASSWORD_REQUIRED} when the host, port, TLS mode or
   *     user name changed and no new password was entered, or when a user name is given without a
   *     password and none is stored
   */
  @Transactional
  public MailSettingsView save(@Valid SaveMailSettings command) {
    Optional<TenantMailSettings> existing = repository.findForCurrentTenant();
    existing.ifPresent(current -> requirePasswordForChangedServer(command, current));
    String storedPassword =
        existing.map(current -> current.getCredentials().passwordEncrypted()).orElse("");
    Credentials credentials = credentials(command, storedPassword);
    Server server = new Server(command.host().strip(), command.port(), command.tlsMode());
    Sender sender = new Sender(command.fromAddress().strip(), command.fromName().strip());
    TenantMailSettings settings =
        existing
            .map(current -> {
              current.change(server, credentials, sender);
              return current;
            })
            .orElseGet(() -> repository.save(new TenantMailSettings(server, credentials, sender)));
    audit("MAIL_SETTINGS_SAVED", settings);
    return view(settings);
  }

  /**
   * The current tenant's SMTP account, without the password.
   *
   * @return the settings, or empty when the tenant sends through the system account
   */
  @Transactional(readOnly = true)
  public Optional<MailSettingsView> find() {
    return repository.findForCurrentTenant().map(TenantMailSettingsService::view);
  }

  /** Removes the current tenant's SMTP account, so its mail goes through the system account. */
  @Transactional
  public void remove() {
    repository
        .findForCurrentTenant()
        .ifPresent(settings -> {
          repository.delete(settings);
          audit("MAIL_SETTINGS_REMOVED", settings);
        });
  }

  /**
   * Encrypts the current tenant's stored password again with the primary key, when an older key
   * encrypted it. The key rotation job calls this for every tenant (KAN-143).
   *
   * @return true if the password was encrypted again
   */
  @Transactional
  public boolean moveToPrimaryKey() {
    Optional<TenantMailSettings> stored = repository.findForCurrentTenant();
    if (stored.isEmpty()) {
      return false;
    }
    TenantMailSettings settings = stored.get();
    Credentials credentials = settings.getCredentials();
    String encrypted = credentials.passwordEncrypted();
    if (encrypted.isEmpty() || cipher.isOnPrimaryKey(encrypted)) {
      return false;
    }
    settings.change(
        settings.getServer(),
        new Credentials(credentials.username(), cipher.reencrypt(encrypted, passwordContext())),
        settings.getSender());
    return true;
  }

  /**
   * The current tenant's SMTP account with its password decrypted, for sending one message.
   *
   * @return the account, or empty when the tenant has none
   */
  @Transactional(readOnly = true)
  public Optional<SmtpAccount> currentAccount() {
    return repository.findForCurrentTenant().map(this::account);
  }

  /**
   * Refuses to keep the stored password when the server it would be sent to changed: a different
   * host (in any case), port or TLS mode, or a different user name, needs the password entered
   * again (KAN-265). A port or TLS change can point the same host name at a different service, or
   * drop the encryption the password was entered for. Clearing the user name drops the stored
   * password instead, so it needs no new one.
   */
  private static void requirePasswordForChangedServer(
      SaveMailSettings command, TenantMailSettings current) {
    String username = command.username().strip();
    if (username.isEmpty() || !command.password().isEmpty()) {
      return;
    }
    Server server = current.getServer();
    boolean serverChanged =
        !server.host().equalsIgnoreCase(command.host().strip())
            || server.port() != command.port()
            || server.tlsMode() != command.tlsMode();
    boolean usernameChanged = !current.getCredentials().username().equals(username);
    if (serverChanged || usernameChanged) {
      throw new DomainException(
          NotificationErrorCode.MAIL_PASSWORD_REQUIRED,
          "The mail server or user name changed; enter the password again so the stored one is "
              + "not sent to a different server.");
    }
  }

  /** Records a mail-settings change, naming only the settings row, never its secrets. */
  private void audit(String action, TenantMailSettings settings) {
    events.publishEvent(
        new AuditEvent(
            action,
            AuditEvent.Outcome.SUCCESS,
            null,
            TARGET,
            settings.getId() == null ? null : settings.getId().toString()));
  }

  /**
   * The credentials to store: none, the new password encrypted, or the stored password kept.
   *
   * @param command the settings as entered
   * @param storedPassword the stored encrypted password, empty when none is stored
   * @return the credentials
   */
  private Credentials credentials(SaveMailSettings command, String storedPassword) {
    String username = command.username().strip();
    if (username.isEmpty()) {
      return Credentials.NONE;
    }
    if (!command.password().isEmpty()) {
      return new Credentials(username, cipher.encrypt(command.password(), passwordContext()));
    }
    if (storedPassword.isEmpty()) {
      throw new DomainException(
          NotificationErrorCode.MAIL_PASSWORD_REQUIRED, "A user name needs a password to sign in");
    }
    return new Credentials(username, storedPassword);
  }

  /**
   * Decrypts a stored account for sending.
   *
   * @param settings the stored settings
   * @return the account with its password in plain text
   */
  private SmtpAccount account(TenantMailSettings settings) {
    Server server = settings.getServer();
    Credentials credentials = settings.getCredentials();
    Sender sender = settings.getSender();
    String password =
        credentials.passwordEncrypted().isEmpty()
            ? ""
            : cipher.decrypt(credentials.passwordEncrypted(), passwordContext());
    return new SmtpAccount(
        server.host(),
        server.port(),
        server.tlsMode(),
        credentials.username(),
        password,
        sender.address(),
        sender.name());
  }

  /**
   * Binds a password to the tenant's row, so a ciphertext copied to another tenant does not
   * decrypt.
   *
   * @return the associated data for the current tenant's password
   */
  private static String passwordContext() {
    return "tenant-mail-settings:" + TenantContext.require() + ":password";
  }

  /**
   * The settings as shown back to staff.
   *
   * @param settings the stored settings
   * @return the view, with no password
   */
  private static MailSettingsView view(TenantMailSettings settings) {
    Server server = settings.getServer();
    Credentials credentials = settings.getCredentials();
    Sender sender = settings.getSender();
    return new MailSettingsView(
        server.host(),
        server.port(),
        server.tlsMode(),
        credentials.username(),
        !credentials.passwordEncrypted().isEmpty(),
        sender.address(),
        sender.name(),
        settings.getVersion());
  }
}
