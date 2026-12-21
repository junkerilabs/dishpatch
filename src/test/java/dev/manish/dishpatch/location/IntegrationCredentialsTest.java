package dev.manish.dishpatch.location;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.support.TestData;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class IntegrationCredentialsTest {

  private final UUID location = UUID.randomUUID();
  private final String publishableKey = TestData.secret("pk_test_", 24);
  private final String secretKey = TestData.secret("sk_test_", 24);
  private final IntegrationCredentials credentials =
      new IntegrationCredentials(
          location,
          IntegrationProvider.STRIPE,
          Map.of("publishableKey", publishableKey),
          Map.of("secretKey", secretKey));

  @Test
  void toString_leavesTheSecretsOut() {
    assertThat(credentials.toString())
        .contains(location.toString(), "STRIPE", "secretKey", publishableKey)
        .doesNotContain(secretKey);
  }

  @Test
  void secret_givesSavedSecrets_andRefusesMissingOnes() {
    assertThat(credentials.secret("secretKey")).isEqualTo(secretKey);
    assertThatIllegalStateException().isThrownBy(() -> credentials.secret("webhookSecret"));
  }

  @Test
  void secretContext_bindsTenantLocationProviderAndName() {
    UUID tenant = UUID.randomUUID();

    assertThat(
            LocationIntegrations.secretContext(
                tenant, location, IntegrationProvider.STRIPE, "secretKey"))
        .isEqualTo("location-integrations:%s:%s:STRIPE:secretKey".formatted(tenant, location));
  }
}
