package dev.manish.dishpatch.location.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.integration.IntegrationErrorCode;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.support.TestData;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LocationIntegrationTest {

  private static final String KEY = TestData.secret("pk_test_", 24);

  @Test
  void newIntegration_isOffAndEmpty() {
    UUID location = UUID.randomUUID();
    LocationIntegration stripe = new LocationIntegration(location, IntegrationProvider.STRIPE);

    assertThat(stripe.getLocationId()).isEqualTo(location);
    assertThat(stripe.getProvider()).isEqualTo(IntegrationProvider.STRIPE);
    assertThat(stripe.isEnabled()).isFalse();
    assertThat(stripe.getSettings()).isEmpty();
    assertThat(stripe.secret("secretKey")).isEmpty();
    assertThat(stripe.getVersion()).isZero();
  }

  @Test
  void replaceSettings_checksEveryValue_andKeepsTheOldOnesWhenOneIsWrong() {
    LocationIntegration stripe = stripe();
    stripe.replaceSettings(Map.of("publishableKey", KEY));

    assertCode(
        () -> stripe.replaceSettings(Map.of("publishableKey", TestData.secret("sk_test_", 24))),
        IntegrationErrorCode.INTEGRATION_SETTING_INVALID);
    assertThat(stripe.getSettings()).containsExactlyEntriesOf(Map.of("publishableKey", KEY));
  }

  @Test
  void putSecret_takesOnlyTheProvidersSecrets_andNeverAnEmptyOne() {
    LocationIntegration stripe = stripe();
    stripe.putSecret("secretKey", "AQ-ciphertext");

    assertThat(stripe.secret("secretKey")).contains("AQ-ciphertext");
    assertCode(
        () -> stripe.putSecret("apiPassword", "x"),
        IntegrationErrorCode.INTEGRATION_SETTING_INVALID);
    assertCode(
        () -> stripe.putSecret("webhookSecret", " "),
        IntegrationErrorCode.INTEGRATION_SETTING_INVALID);
    assertCode(
        () -> stripe.putSecret("webhookSecret", null),
        IntegrationErrorCode.INTEGRATION_SETTING_INVALID);
  }

  @Test
  void enable_needsEverySettingAndSecret() {
    LocationIntegration stripe = stripe();
    stripe.putSecret("secretKey", "c1");
    stripe.putSecret("webhookSecret", "c2");
    assertCode(stripe::enable, IntegrationErrorCode.INTEGRATION_INCOMPLETE);

    stripe.replaceSettings(Map.of("publishableKey", KEY));
    stripe.removeSecret("webhookSecret");
    assertCode(stripe::enable, IntegrationErrorCode.INTEGRATION_INCOMPLETE);

    stripe.putSecret("webhookSecret", "c2");
    stripe.enable();
    assertThat(stripe.isEnabled()).isTrue();
    stripe.disable();
    assertThat(stripe.isEnabled()).isFalse();
  }

  @Test
  void removeSecret_turnsTheIntegrationOff_unlessTheSecretWasMissing() {
    LocationIntegration stripe = stripe();
    stripe.replaceSettings(Map.of("publishableKey", KEY));
    stripe.putSecret("secretKey", "c1");
    stripe.putSecret("webhookSecret", "c2");
    stripe.enable();

    stripe.removeSecret("unknown");
    assertThat(stripe.isEnabled()).isTrue();
    stripe.removeSecret("secretKey");
    assertThat(stripe.isEnabled()).isFalse();
    assertThat(stripe.secret("secretKey")).isEmpty();
  }

  @Test
  void replaceSettings_missingNeededSetting_turnsTheIntegrationOff() {
    LocationIntegration stripe = stripe();
    stripe.replaceSettings(Map.of("publishableKey", KEY));
    stripe.putSecret("secretKey", "c1");
    stripe.putSecret("webhookSecret", "c2");
    stripe.enable();

    stripe.replaceSettings(Map.of("publishableKey", KEY));
    assertThat(stripe.isEnabled()).isTrue();
    stripe.replaceSettings(Map.of());
    assertThat(stripe.isEnabled()).isFalse();
  }

  private static LocationIntegration stripe() {
    return new LocationIntegration(UUID.randomUUID(), IntegrationProvider.STRIPE);
  }

  private static void assertCode(Runnable call, IntegrationErrorCode code) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(code));
  }
}
