package dev.manish.dishpatch.location.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import dev.manish.dishpatch.location.IntegrationProvider;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.Map;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

class LocationIntegrationTest {

  private static final Map<String, String> SETTINGS =
      Map.of("developerId", "dev-12345", "keyId", "key-12345");

  private final LocationIntegration integration =
      new LocationIntegration(UUID.randomUUID(), IntegrationProvider.DOORDASH);

  @Test
  void newIntegration_isOffAndEmpty() {
    assertThat(integration.isEnabled()).isFalse();
    assertThat(integration.isComplete()).isFalse();
    assertThat(integration.getSettings()).isEmpty();
    assertThat(integration.secret("signingSecret")).isEmpty();
  }

  @Test
  void replaceSettings_oneWrong_keepsTheOldOnes() {
    integration.replaceSettings(SETTINGS);

    assertRefused(
        () -> integration.replaceSettings(Map.of("developerId", "no spaces allowed")),
        LocationErrorCode.INTEGRATION_SETTING_INVALID);
    assertRefused(
        () -> integration.replaceSettings(Map.of("storeId", "store-1234")),
        LocationErrorCode.INTEGRATION_SETTING_INVALID);
    assertThat(integration.getSettings()).isEqualTo(SETTINGS);
  }

  @Test
  void turnOn_needsEverySettingAndSecret() {
    integration.replaceSettings(SETTINGS);
    integration.putSecret("signingSecret", "c1");
    assertRefused(() -> integration.turnOn(true), LocationErrorCode.INTEGRATION_INCOMPLETE);

    integration.putSecret("webhookAuthorization", "c2");
    integration.turnOn(true);
    assertThat(integration.isEnabled()).isTrue();
    assertThat(integration.secret("webhookAuthorization")).contains("c2");

    integration.turnOn(false);
    assertThat(integration.isEnabled()).isFalse();
  }

  @Test
  void replaceSettings_leavingOneOut_turnsItOff() {
    integration.replaceSettings(SETTINGS);
    integration.putSecret("signingSecret", "c1");
    integration.putSecret("webhookAuthorization", "c2");
    integration.turnOn(true);

    integration.replaceSettings(Map.of("developerId", "dev-12345"));

    assertThat(integration.isEnabled()).isFalse();
  }

  private static void assertRefused(ThrowingCallable call, LocationErrorCode code) {
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(call)
        .satisfies(refused -> assertThat(refused.code()).isEqualTo(code));
  }
}
