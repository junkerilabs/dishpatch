package dev.manish.dishpatch.location;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class IntegrationCredentialsTest {

  private final UUID location = UUID.randomUUID();
  private final IntegrationCredentials credentials =
      new IntegrationCredentials(
          location,
          IntegrationProvider.STRIPE,
          Map.of("publishableKey", "pk_test_aaaaaaaaaaaa"),
          Map.of("secretKey", "plain-secret-value"));

  @Test
  void toString_leavesTheSecretsOut() {
    assertThat(credentials.toString())
        .contains(location.toString(), "STRIPE", "secretKey", "pk_test_aaaaaaaaaaaa")
        .doesNotContain("plain-secret-value");
  }

  @Test
  void secret_givesSavedSecrets_andRefusesMissingOnes() {
    assertThat(credentials.secret("secretKey")).isEqualTo("plain-secret-value");
    assertThatIllegalStateException().isThrownBy(() -> credentials.secret("webhookSecret"));
  }

  @Test
  void secretContext_bindsTenantLocationProviderAndName() {
    UUID tenant = UUID.randomUUID();

    assertThat(
            LocationIntegrations.secretContext(
                tenant, location, IntegrationProvider.STRIPE, "secretKey"))
        .isEqualTo("location-integrations:" + tenant + ":" + location + ":STRIPE:secretKey");
  }
}
