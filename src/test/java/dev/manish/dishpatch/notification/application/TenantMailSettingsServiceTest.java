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
import dev.manish.dishpatch.support.TestData;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.encrypt.Encryptors;

class TenantMailSettingsServiceTest {

  private static final String FROM = TestData.email();

  private final TenantMailSettingsRepository repository = mock();
  private final TenantMailSettingsService service =
      new TenantMailSettingsService(repository, Encryptors.noOpText());

  @Test
  void save_blankUserName_storesNoSignIn() {
    when(repository.findForCurrentTenant()).thenReturn(Optional.empty());
    ArgumentCaptor<TenantMailSettings> saved = ArgumentCaptor.captor();
    when(repository.save(saved.capture())).thenAnswer(call -> call.getArgument(0));

    service.save(command("  ", TestData.password()));

    assertThat(saved.getValue().getCredentials()).isEqualTo(Credentials.NONE);
  }

  @Test
  void currentAccount_withoutSignIn_hasAnEmptyPassword() {
    TenantMailSettings settings =
        new TenantMailSettings(
            new Server("smtp.pasta.test", 587, TlsMode.STARTTLS),
            Credentials.NONE,
            new Sender(FROM, "Pasta Place"));
    when(repository.findForCurrentTenant()).thenReturn(Optional.of(settings));

    Optional<SmtpAccount> account = service.currentAccount();

    assertThat(account)
        .get()
        .extracting(SmtpAccount::username, SmtpAccount::password)
        .containsExactly("", "");
  }

  @Test
  void saveMailSettings_toString_leavesTheSignInOut() {
    String password = TestData.password();

    assertThat(command("shop-user", password).toString())
        .isEqualTo("SaveMailSettings[host=smtp.pasta.test, port=587, tlsMode=STARTTLS]")
        .doesNotContain(password);
  }

  private static SaveMailSettings command(String username, String password) {
    return new SaveMailSettings(
        "smtp.pasta.test", 587, TlsMode.STARTTLS, username, password, FROM, "Pasta Place");
  }
}
