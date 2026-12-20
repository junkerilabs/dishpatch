package dev.manish.dishpatch.notification.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.manish.dishpatch.notification.domain.TenantMailSettings.Credentials;
import dev.manish.dishpatch.notification.domain.TenantMailSettings.Sender;
import dev.manish.dishpatch.notification.domain.TenantMailSettings.Server;
import dev.manish.dishpatch.support.TestData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class TenantMailSettingsTest {

  private static final Server SERVER = new Server("smtp.pasta.test", 587, TlsMode.STARTTLS);
  private static final Sender SENDER = new Sender(TestData.email(), "Pasta Place");

  @Test
  void getCredentials_withoutSignIn_isNone() {
    TenantMailSettings settings = new TenantMailSettings(SERVER, Credentials.NONE, SENDER);

    assertThat(settings.getCredentials()).isEqualTo(Credentials.NONE);
  }

  @Test
  void getCredentials_withSignIn_keepsTheEncryptedPassword() {
    Credentials credentials = new Credentials("shop-user", TestData.hex(32));

    TenantMailSettings settings = new TenantMailSettings(SERVER, credentials, SENDER);

    assertThat(settings.getCredentials()).isEqualTo(credentials);
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 65_536})
  void server_portOutOfRange_isRefused(int port) {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new Server("smtp.pasta.test", port, TlsMode.STARTTLS))
        .withMessageContaining("port");
  }

  @ParameterizedTest
  @CsvSource({"shop-user, ''", "'', encrypted"})
  void credentials_nameWithoutPasswordOrPasswordWithoutName_isRefused(
      String username, String passwordEncrypted) {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new Credentials(username, passwordEncrypted));
  }

  @Test
  void credentials_toString_leavesTheNameAndPasswordOut() {
    String passwordEncrypted = TestData.hex(32);

    assertThat(new Credentials("shop-user", passwordEncrypted).toString())
        .isEqualTo("Credentials[signsIn=true]")
        .doesNotContain(passwordEncrypted);
  }

  @Test
  void credentials_none_toString_saysItDoesNotSignIn() {
    assertThat(Credentials.NONE.toString()).isEqualTo("Credentials[signsIn=false]");
  }
}
