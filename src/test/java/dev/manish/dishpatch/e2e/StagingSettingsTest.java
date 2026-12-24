package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.support.TestData;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StagingSettingsTest {

  private final String ownerPassword = TestData.password();
  private final String stripeKey = "sk_test_%s".formatted(TestData.password());

  @Test
  void completeEnvironments_areRead_withDefaultsForTheOptionalSettings() {
    UUID location = UUID.randomUUID();
    Map<String, String> env = complete(location);

    StagingSettings settings = StagingSettings.from(env);

    assertThat(settings.baseUrl()).hasToString("http://127.0.0.1:8080");
    assertThat(settings.mailpitUrl()).hasToString("http://127.0.0.1:8025");
    assertThat(settings.locationId()).isEqualTo(location);
    assertThat(settings.ownerPassword()).isEqualTo(ownerPassword);
    assertThat(settings.turnstileResponse()).isEqualTo("turnstile-test-response");
    assertThat(settings.printer().port()).isEqualTo(8883);
    assertThat(settings.printer().cpuId()).isEqualTo("STAGINGPRN1");
  }

  @Test
  void everyProblem_isNamed_withoutShowingAnyValue() {
    Map<String, String> env = complete(UUID.randomUUID());
    env.remove(StagingSettings.OPERATOR_TOTP_KEY);
    env.put(StagingSettings.LOCATION_ID_KEY, "not-a-uuid");
    env.put(StagingSettings.MQTT_PORT_KEY, "99999");
    env.put(StagingSettings.URL_KEY, "nowhere");
    env.put(StagingSettings.MAILPIT_URL_KEY, "ftp://127.0.0.1:8025");

    assertThatThrownBy(() -> StagingSettings.from(env))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("STAGING_OPERATOR_TOTP_KEY is not set")
        .hasMessageContaining("STAGING_LOCATION_ID is not a UUID")
        .hasMessageContaining("STAGING_MQTT_PORT is not a port")
        .hasMessageContaining("STAGING_URL is not an http(s) address")
        .hasMessageContaining("STAGING_MAILPIT_URL is not an http(s) address")
        .hasMessageNotContaining(ownerPassword);
  }

  @Test
  void liveStripeKeys_areRefused_soTheCheckNeverPaysForReal() {
    Map<String, String> env = complete(UUID.randomUUID());
    String liveKey = "sk_live_%s".formatted(TestData.password());
    env.put(StagingSettings.STRIPE_API_KEY, liveKey);

    assertThatThrownBy(() -> StagingSettings.from(env))
        .hasMessageContaining("STAGING_STRIPE_API_KEY is not a Stripe test-mode key")
        .hasMessageNotContaining(liveKey);
  }

  @Test
  void scanSettings_needOnlyTheSignInVariables() {
    Map<String, String> env = complete(UUID.randomUUID());
    env.remove(StagingSettings.STRIPE_API_KEY);
    env.remove(StagingSettings.PRINTER_PASSWORD_KEY);
    env.remove(StagingSettings.LOCATION_ID_KEY);

    StagingSettings.Scan scan = StagingSettings.scan(env);

    assertThat(scan.baseUrl()).hasToString("http://127.0.0.1:8080");
    assertThat(scan.tenantSlug()).isEqualTo("rehearsal-20261223");
    assertThat(scan.ownerPassword()).isEqualTo(ownerPassword);
    assertThat(scan.operatorTotpKey()).isEqualTo("JBSWY3DPEHPK3PXP");
  }

  @Test
  void missingScanSettings_areNamed_withoutShowingAnyValue() {
    Map<String, String> env = complete(UUID.randomUUID());
    env.remove(StagingSettings.OPERATOR_TOTP_KEY);
    env.remove(StagingSettings.OWNER_EMAIL_KEY);

    assertThatThrownBy(() -> StagingSettings.scan(env))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("The security scan can't sign in")
        .hasMessageContaining("STAGING_OPERATOR_TOTP_KEY is not set")
        .hasMessageContaining("STAGING_OWNER_EMAIL is not set")
        .hasMessageNotContaining(ownerPassword);
  }

  private Map<String, String> complete(UUID location) {
    Map<String, String> env = new HashMap<>();
    env.put(StagingSettings.URL_KEY, "http://127.0.0.1:8080/");
    env.put(StagingSettings.TENANT_SLUG_KEY, "rehearsal-20261223");
    env.put(StagingSettings.LOCATION_ID_KEY, location.toString());
    env.put(StagingSettings.OWNER_EMAIL_KEY, TestData.email());
    env.put(StagingSettings.OWNER_PASSWORD_KEY, ownerPassword);
    env.put(StagingSettings.OPERATOR_EMAIL_KEY, TestData.email());
    env.put(StagingSettings.OPERATOR_PASSWORD_KEY, TestData.password());
    env.put(StagingSettings.OPERATOR_TOTP_KEY, "JBSWY3DPEHPK3PXP");
    env.put(StagingSettings.STRIPE_API_KEY, stripeKey);
    env.put(StagingSettings.TURNSTILE_RESPONSE_KEY, "turnstile-test-response");
    env.put(StagingSettings.MQTT_HOST_KEY, "mqtt.staging.example.com");
    env.put(StagingSettings.PRINTER_CPU_ID_KEY, "STAGINGPRN1");
    env.put(StagingSettings.PRINTER_PASSWORD_KEY, TestData.password());
    return env;
  }
}
