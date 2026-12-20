package dev.manish.dishpatch.notification.application;

import dev.manish.dishpatch.notification.domain.SmtpAccount;
import dev.manish.dishpatch.notification.domain.TenantMailSettings;
import dev.manish.dishpatch.notification.domain.TenantMailSettings.Credentials;
import dev.manish.dishpatch.notification.domain.TenantMailSettings.Sender;
import dev.manish.dishpatch.notification.domain.TenantMailSettings.Server;
import dev.manish.dishpatch.notification.infrastructure.TenantMailSettingsRepository;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import jakarta.validation.Valid;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

/**
 * Saves, shows and removes the current restaurant's SMTP account. Every method needs a bound
 * tenant. The password is encrypted before it is stored and is never shown back; an empty password
 * on save keeps the stored one.
 */
@Service
@Validated
public class TenantMailSettingsService {

  private final TenantMailSettingsRepository repository;
  private final SecretCipher cipher;

  /**
   * Creates the service.
   *
   * @param repository the tenant SMTP accounts
   * @param cipher encrypts and decrypts their passwords
   */
  public TenantMailSettingsService(TenantMailSettingsRepository repository, SecretCipher cipher) {
    this.repository = repository;
    this.cipher = cipher;
  }

  /**
   * Creates or replaces the current tenant's SMTP account.
   *
   * @param command the settings as entered
   * @return the saved settings, without the password
   * @throws IllegalArgumentException when a user name is given without a password and none is
   *     stored
   */
  @Transactional
  public MailSettingsView save(@Valid SaveMailSettings command) {
    Optional<TenantMailSettings> existing = repository.findForCurrentTenant();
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
    repository.findForCurrentTenant().ifPresent(repository::delete);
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
      throw new IllegalArgumentException("A user name needs a password to sign in");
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
