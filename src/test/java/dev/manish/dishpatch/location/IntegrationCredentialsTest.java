package dev.manish.dishpatch.location;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import dev.manish.dishpatch.support.TestData;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class IntegrationCredentialsTest {

  private static final String SECRET = TestData.secret("", 43);

  private final IntegrationCredentials credentials =
      new IntegrationCredentials(
          UUID.randomUUID(),
          IntegrationProvider.DOORDASH,
          Map.of("developerId", "dev-12345"),
          Map.of("signingSecret", SECRET));

  @Test
  void settingAndSecret_giveTheValue() {
    assertThat(credentials.setting("developerId")).isEqualTo("dev-12345");
    assertThat(credentials.secret("signingSecret")).isEqualTo(SECRET);
  }

  @Test
  void settingAndSecret_missing_areRefused() {
    assertThatIllegalStateException().isThrownBy(() -> credentials.setting("keyId"));
    assertThatIllegalStateException()
        .isThrownBy(() -> credentials.secret("webhookAuthorization"))
        .withMessageContaining("webhookAuthorization");
  }

  @Test
  void toString_namesTheSecretsWithoutTheirValues() {
    assertThat(credentials.toString()).contains("signingSecret").doesNotContain(SECRET);
  }
}
