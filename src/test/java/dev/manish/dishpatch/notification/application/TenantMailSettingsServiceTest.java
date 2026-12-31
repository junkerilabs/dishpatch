package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.notification.NotificationErrorCode;
import dev.manish.dishpatch.notification.domain.SmtpAccount;
import dev.manish.dishpatch.notification.domain.TenantMailSettings;
import dev.manish.dishpatch.notification.domain.TenantMailSettings.Credentials;
import dev.manish.dishpatch.notification.domain.TenantMailSettings.Sender;
import dev.manish.dishpatch.notification.domain.TenantMailSettings.Server;
import dev.manish.dishpatch.notification.domain.TlsMode;
import dev.manish.dishpatch.notification.infrastructure.TenantMailSettingsRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.ThrowawayKeysets;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

class TenantMailSettingsServiceTest {

  private static final String SECRET = TestData.secret("", 16);
  private static final String SENDER = TestData.email();

  /** Whatever is stored now. */
  private static final IfMatch ANY = IfMatch.require("*");

  private static final String KEYSET = ThrowawayKeysets.generate();

  private final TenantMailSettingsRepository repository = mock();
  private final SecretCipher cipher = ThrowawayKeysets.cipher(KEYSET);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final TenantMailSettingsService service =
      new TenantMailSettingsService(repository, cipher, events);
  private TenantContext.Scope tenant;

  @BeforeEach
  void bindTenant() {
    tenant = TenantContext.open(UUID.randomUUID());
    when(repository.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @Test
  void save_password_isStoredEncryptedAndDecryptsForSending() {
    when(repository.findForCurrentTenant()).thenReturn(Optional.empty());
    ArgumentCaptor<TenantMailSettings> saved = ArgumentCaptor.captor();
    when(repository.saveAndFlush(saved.capture())).thenAnswer(call -> call.getArgument(0));

    service.save(ANY, command("shop-user", SECRET));

    String stored = saved.getValue().getCredentials().passwordEncrypted();
    assertThat(stored).doesNotContain(SECRET);
    when(repository.findForCurrentTenant()).thenReturn(Optional.of(saved.getValue()));
    assertThat(service.currentAccount()).get().extracting(SmtpAccount::password).isEqualTo(SECRET);
  }

  @Test
  void moveToPrimaryKey_afterRotation_encryptsThePasswordAgain() {
    TenantMailSettings settings = withPassword(cipher, SECRET);
    String before = settings.getCredentials().passwordEncrypted();
    SecretCipher rotated = ThrowawayKeysets.cipher(ThrowawayKeysets.rotate(KEYSET));
    TenantMailSettingsService afterRotation =
        new TenantMailSettingsService(repository, rotated, events);
    when(repository.findForCurrentTenant()).thenReturn(Optional.of(settings));

    assertThat(afterRotation.moveToPrimaryKey()).isTrue();

    String after = settings.getCredentials().passwordEncrypted();
    assertThat(after).isNotEqualTo(before);
    assertThat(rotated.isOnPrimaryKey(after)).isTrue();
    assertThat(settings.getCredentials().username()).isEqualTo("shop-user");
    assertThat(afterRotation.currentAccount())
        .get()
        .extracting(SmtpAccount::password)
        .isEqualTo(SECRET);
    assertThat(afterRotation.moveToPrimaryKey()).isFalse();
  }

  @Test
  void moveToPrimaryKey_nothingToMove_changesNothing() {
    when(repository.findForCurrentTenant()).thenReturn(Optional.empty());
    assertThat(service.moveToPrimaryKey()).isFalse();

    TenantMailSettings onPrimary = withPassword(cipher, SECRET);
    String stored = onPrimary.getCredentials().passwordEncrypted();
    when(repository.findForCurrentTenant()).thenReturn(Optional.of(onPrimary));
    assertThat(service.moveToPrimaryKey()).isFalse();
    assertThat(onPrimary.getCredentials().passwordEncrypted()).isEqualTo(stored);

    TenantMailSettings noSignIn =
        new TenantMailSettings(
            new Server("smtp.pasta.test", 587, TlsMode.STARTTLS),
            Credentials.NONE,
            new Sender(SENDER, "Pasta Place"));
    when(repository.findForCurrentTenant()).thenReturn(Optional.of(noSignIn));
    assertThat(service.moveToPrimaryKey()).isFalse();
  }

  @Test
  void save_hostChangedWithoutNewPassword_isRefusedAndKeepsStoredSettings() {
    TenantMailSettings settings = withPassword(cipher, SECRET);
    when(repository.findForCurrentTenant()).thenReturn(Optional.of(settings));

    assertThatThrownBy(() ->
            service.save(
                ANY,
                new SaveMailSettings(
                    "smtp.other.test",
                    587,
                    TlsMode.STARTTLS,
                    "shop-user",
                    "",
                    SENDER,
                    "Pasta Place")))
        .isInstanceOfSatisfying(
            DomainException.class,
            error ->
                assertThat(error.code()).isEqualTo(NotificationErrorCode.MAIL_PASSWORD_REQUIRED));
    assertThat(settings.getServer().host()).isEqualTo("smtp.pasta.test");
    assertThat(service.currentAccount()).get().extracting(SmtpAccount::password).isEqualTo(SECRET);
  }

  @Test
  void save_usernameChangedWithoutNewPassword_isRefused() {
    TenantMailSettings settings = withPassword(cipher, SECRET);
    when(repository.findForCurrentTenant()).thenReturn(Optional.of(settings));

    assertThatThrownBy(() -> service.save(ANY, command("other-user", "")))
        .isInstanceOfSatisfying(
            DomainException.class,
            error ->
                assertThat(error.code()).isEqualTo(NotificationErrorCode.MAIL_PASSWORD_REQUIRED));
  }

  @Test
  void save_portOrTlsModeChangedWithoutNewPassword_isRefused() {
    TenantMailSettings settings = withPassword(cipher, SECRET);
    when(repository.findForCurrentTenant()).thenReturn(Optional.of(settings));

    // Same host and user name, but a different port can be a different service (KAN-265).
    assertThatThrownBy(() ->
            service.save(
                ANY,
                new SaveMailSettings(
                    "smtp.pasta.test",
                    465,
                    TlsMode.STARTTLS,
                    "shop-user",
                    "",
                    SENDER,
                    "Pasta Place")))
        .isInstanceOfSatisfying(
            DomainException.class,
            error ->
                assertThat(error.code()).isEqualTo(NotificationErrorCode.MAIL_PASSWORD_REQUIRED));
    // And a weaker TLS mode must not reuse the password entered for an encrypted connection.
    assertThatThrownBy(() ->
            service.save(
                ANY,
                new SaveMailSettings(
                    "smtp.pasta.test", 587, TlsMode.NONE, "shop-user", "", SENDER, "Pasta Place")))
        .isInstanceOfSatisfying(
            DomainException.class,
            error ->
                assertThat(error.code()).isEqualTo(NotificationErrorCode.MAIL_PASSWORD_REQUIRED));
    assertThat(settings.getServer().port()).isEqualTo(587);
    assertThat(settings.getServer().tlsMode()).isEqualTo(TlsMode.STARTTLS);
    assertThat(service.currentAccount()).get().extracting(SmtpAccount::password).isEqualTo(SECRET);
  }

  @Test
  void save_sameServerAndUsernameWithoutPassword_keepsStoredPasswordAndAudits() {
    TenantMailSettings settings = withPassword(cipher, SECRET);
    when(repository.findForCurrentTenant()).thenReturn(Optional.of(settings));

    service.save(
        ANY,
        new SaveMailSettings(
            "SMTP.PASTA.TEST", 587, TlsMode.STARTTLS, "shop-user", "", SENDER, "Pasta Place"));

    assertThat(service.currentAccount()).get().extracting(SmtpAccount::password).isEqualTo(SECRET);
    ArgumentCaptor<AuditEvent> event = ArgumentCaptor.captor();
    verify(events).publishEvent(event.capture());
    assertThat(event.getValue().action()).isEqualTo("MAIL_SETTINGS_SAVED");
    assertThat(event.getValue().toString()).doesNotContain(SECRET).doesNotContain("shop-user");
  }

  @Test
  void save_hostChangedWithNewPassword_storesTheNewPassword() {
    TenantMailSettings settings = withPassword(cipher, SECRET);
    when(repository.findForCurrentTenant()).thenReturn(Optional.of(settings));
    String replacement = TestData.secret("", 16);

    service.save(
        ANY,
        new SaveMailSettings(
            "smtp.other.test",
            587,
            TlsMode.STARTTLS,
            "shop-user",
            replacement,
            SENDER,
            "Pasta Place"));

    assertThat(service.currentAccount())
        .get()
        .extracting(SmtpAccount::host, SmtpAccount::password)
        .containsExactly("smtp.other.test", replacement);
  }

  @Test
  void candidate_withoutPassword_carriesTheStoredOneForTheSameServerOnly() {
    TenantMailSettings settings = withPassword(cipher, SECRET);
    when(repository.findForCurrentTenant()).thenReturn(Optional.of(settings));

    assertThat(service.candidate(ANY, command("shop-user", "")).password()).isEqualTo(SECRET);
    assertThatThrownBy(() -> service.candidate(ANY, command("other-user", "")))
        .isInstanceOfSatisfying(
            DomainException.class,
            error ->
                assertThat(error.code()).isEqualTo(NotificationErrorCode.MAIL_PASSWORD_REQUIRED));
  }

  @Test
  void candidate_neverSaved_needsPasswordOnlyForUserName() {
    when(repository.findForCurrentTenant()).thenReturn(Optional.empty());

    assertThat(service.candidate(ANY, command(" ", "")))
        .extracting(SmtpAccount::username, SmtpAccount::password)
        .containsExactly("", "");
    assertThat(service.candidate(ANY, command("shop-user", SECRET)).password()).isEqualTo(SECRET);
    assertThatThrownBy(() -> service.candidate(ANY, command("shop-user", "")))
        .isInstanceOfSatisfying(
            DomainException.class,
            error ->
                assertThat(error.code()).isEqualTo(NotificationErrorCode.MAIL_PASSWORD_REQUIRED));
  }

  @Test
  void remove_auditsTheRemoval() {
    TenantMailSettings settings = withPassword(cipher, SECRET);
    when(repository.findForCurrentTenant()).thenReturn(Optional.of(settings));

    service.remove();

    verify(repository).delete(settings);
    ArgumentCaptor<AuditEvent> event = ArgumentCaptor.captor();
    verify(events).publishEvent(event.capture());
    assertThat(event.getValue().action()).isEqualTo("MAIL_SETTINGS_REMOVED");
  }

  @Test
  void save_blankUserName_storesNoSignIn() {
    when(repository.findForCurrentTenant()).thenReturn(Optional.empty());
    ArgumentCaptor<TenantMailSettings> saved = ArgumentCaptor.captor();
    when(repository.saveAndFlush(saved.capture())).thenAnswer(call -> call.getArgument(0));

    service.save(ANY, command("  ", "ignored"));

    assertThat(saved.getValue().getCredentials()).isEqualTo(Credentials.NONE);
  }

  @Test
  void currentAccount_withoutSignIn_hasAnEmptyPassword() {
    TenantMailSettings settings =
        new TenantMailSettings(
            new Server("smtp.pasta.test", 587, TlsMode.STARTTLS),
            Credentials.NONE,
            new Sender(SENDER, "Pasta Place"));
    when(repository.findForCurrentTenant()).thenReturn(Optional.of(settings));

    Optional<SmtpAccount> account = service.currentAccount();

    assertThat(account)
        .get()
        .extracting(SmtpAccount::username, SmtpAccount::password)
        .containsExactly("", "");
  }

  @Test
  void saveMailSettings_toString_leavesTheSignInOut() {
    assertThat(command("shop-user", SECRET).toString())
        .isEqualTo("SaveMailSettings[host=smtp.pasta.test, port=587, tlsMode=STARTTLS]");
  }

  private static TenantMailSettings withPassword(SecretCipher cipher, String password) {
    String context = "tenant-mail-settings:" + TenantContext.require() + ":password";
    return new TenantMailSettings(
        new Server("smtp.pasta.test", 587, TlsMode.STARTTLS),
        new Credentials("shop-user", cipher.encrypt(password, context)),
        new Sender(SENDER, "Pasta Place"));
  }

  private static SaveMailSettings command(String username, String password) {
    return new SaveMailSettings(
        "smtp.pasta.test", 587, TlsMode.STARTTLS, username, password, SENDER, "Pasta Place");
  }
}
