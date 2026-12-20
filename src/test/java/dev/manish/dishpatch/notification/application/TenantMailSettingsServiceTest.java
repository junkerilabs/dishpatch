package dev.manish.dishpatch.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.notification.domain.SmtpAccount;
import dev.manish.dishpatch.notification.domain.TenantMailSettings;
import dev.manish.dishpatch.notification.domain.TenantMailSettings.Credentials;
import dev.manish.dishpatch.notification.domain.TenantMailSettings.Sender;
import dev.manish.dishpatch.notification.domain.TenantMailSettings.Server;
import dev.manish.dishpatch.notification.domain.TlsMode;
import dev.manish.dishpatch.notification.infrastructure.TenantMailSettingsRepository;
import dev.manish.dishpatch.shared.secrets.SecretCipher;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.ThrowawayKeysets;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class TenantMailSettingsServiceTest {

  private static final String SECRET = TestData.secret("", 16);
  private static final String SENDER = TestData.email();

  private static final String KEYSET = ThrowawayKeysets.generate();

  private final TenantMailSettingsRepository repository = mock();
  private final SecretCipher cipher = ThrowawayKeysets.cipher(KEYSET);
  private final TenantMailSettingsService service =
      new TenantMailSettingsService(repository, cipher);
  private TenantContext.Scope tenant;

  @BeforeEach
  void bindTenant() {
    tenant = TenantContext.open(UUID.randomUUID());
  }

  @AfterEach
  void unbindTenant() {
    tenant.close();
  }

  @Test
  void save_password_isStoredEncryptedAndDecryptsForSending() {
    when(repository.findForCurrentTenant()).thenReturn(Optional.empty());
    ArgumentCaptor<TenantMailSettings> saved = ArgumentCaptor.captor();
    when(repository.save(saved.capture())).thenAnswer(call -> call.getArgument(0));

    service.save(command("shop-user", SECRET));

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
    TenantMailSettingsService afterRotation = new TenantMailSettingsService(repository, rotated);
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
  void save_blankUserName_storesNoSignIn() {
    when(repository.findForCurrentTenant()).thenReturn(Optional.empty());
    ArgumentCaptor<TenantMailSettings> saved = ArgumentCaptor.captor();
    when(repository.save(saved.capture())).thenAnswer(call -> call.getArgument(0));

    service.save(command("  ", "ignored"));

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
