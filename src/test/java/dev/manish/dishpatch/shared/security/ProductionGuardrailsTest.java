package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.TestData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * A production deploy with a weak setting doesn't start; staging and the load test do (KAN-275).
 */
class ProductionGuardrailsTest {

  private static final String TEST_SECRET = "1x0000000000000000000000000000000AA";
  private static final String TEST_SITE = "1x00000000000000000000AA";

  /** What a production deploy sets, as deploy/.env.example describes it. */
  private final ApplicationContextRunner production =
      new ApplicationContextRunner()
          .withUserConfiguration(ProductionGuardrails.class)
          .withInitializer(context -> context.getEnvironment().setActiveProfiles("prod"))
          .withPropertyValues(
              "DEPLOY_ENVIRONMENT=production",
              "dishpatch.security.turnstile.secret-key=" + TestData.secret("0x4AAAA", 28),
              "dishpatch.security.turnstile.site-key=" + TestData.secret("0x4AAAA", 15),
              "dishpatch.security.access-tokens.issuer=https://api.example.com",
              "dishpatch.security.platform-access.allowed-networks=203.0.113.0/24",
              "dishpatch.identity.operator-invitations.url=",
              "dishpatch.media.bucket.public-url=",
              "dishpatch.cors.allowed-origins=https://app.example.com,https://admin.example.com",
              "management.otlp.metrics.export.enabled=false",
              "management.otlp.metrics.export.url=",
              "spring.datasource.url=jdbc:postgresql://db:25060/dishpatch"
                  + "?sslmode=verify-full&sslrootcert=/ca.crt");

  @Test
  void completeSettings_start() {
    production.run(context -> assertThat(context).hasNotFailed());
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "dishpatch.security.turnstile.enabled=false | TURNSTILE_ENABLED",
        "dishpatch.security.turnstile.secret-key=" + TEST_SECRET + " | TURNSTILE_SECRET_KEY",
        "dishpatch.security.turnstile.site-key=" + TEST_SITE + " | TURNSTILE_SITE_KEY",
        "dishpatch.security.access-tokens.issuer=http://api.test | access-tokens.issuer",
        "dishpatch.identity.password-reset.url=http://app.test/r | password-reset.url",
        "dishpatch.identity.invitations.url=http://app.test/i | identity.invitations.url",
        "dishpatch.identity.operator-invitations.url=http://a.test/i | operator-invitations.url",
        "dishpatch.identity.email-verification.url=http://app.test/v | email-verification.url",
        "dishpatch.identity.email-change.url=http://app.test/c | email-change.url",
        "dishpatch.order-emails.guest-order-url=http://app.test/o | guest-order-url",
        "dishpatch.stripe.connect.onboarding-return-url=http://a.test | onboarding-return-url",
        "dishpatch.stripe.connect.onboarding-refresh-url=http://a.test | onboarding-refresh-url",
        "dishpatch.stripe.connect.oauth-redirect-url=http://a.test | oauth-redirect-url",
        "dishpatch.media.bucket.endpoint=http://s3.test | media.bucket.endpoint",
        "dishpatch.media.bucket.public-url=http://cdn.test | media.bucket.public-url",
        "management.opentelemetry.tracing.export.otlp.endpoint=http://t.test | tracing.export.otlp",
        "dishpatch.cors.allowed-origins=https://app.test,http://b.test | cors.allowed-origins",
        "dishpatch.security.platform-access.allowed-networks= | PLATFORM_ALLOWED_NETWORKS",
        "spring.datasource.url=jdbc:postgresql://db/dishpatch | DATABASE_URL",
        "spring.datasource.url=jdbc:postgresql://db/dishpatch?sslmode=require | DATABASE_URL"
      })
  void weakSetting_stopsTheStart_namingIt(String setting, String named) {
    production
        .withPropertyValues(setting)
        .run(context ->
            assertThat(context)
                .getFailure()
                .rootCause()
                .hasMessageStartingWith("Production cannot start: ")
                .hasMessageContaining(named));
  }

  @Test
  void operatorsFromAnyAddress_startOnlyWhenSaidOnPurpose() {
    production
        .withPropertyValues("dishpatch.security.platform-access.allowed-networks=0.0.0.0/0,::/0")
        .run(context -> assertThat(context).hasNotFailed());
  }

  @ParameterizedTest
  @ValueSource(strings = {"http://metrics.test/v1/metrics", ""})
  void metricsWithoutHttpsAddress_stopTheStart(String url) {
    production
        .withPropertyValues(
            "management.otlp.metrics.export.enabled=true",
            "management.otlp.metrics.export.url=" + url)
        .run(context ->
            assertThat(context).getFailure().rootCause().hasMessageContaining("OTLP_METRICS_URL"));
  }

  @Test
  void everyProblemIsNamedAtOnce_andNoValueIsShown() {
    production
        .withPropertyValues(
            "dishpatch.security.turnstile.secret-key=" + TEST_SECRET,
            "spring.datasource.url=jdbc:postgresql://app:hunter2@db/dishpatch")
        .run(context ->
            assertThat(context)
                .getFailure()
                .rootCause()
                .hasMessageContaining("TURNSTILE_SECRET_KEY")
                .hasMessageContaining("DATABASE_URL")
                .hasMessageNotContaining(TEST_SECRET)
                .hasMessageNotContaining("hunter2"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"staging", "load-test"})
  void testDeploys_startWithTestKeysAndTheirOwnDatabaseContainer(String environment) {
    weak(environment).run(context -> assertThat(context).hasNotFailed());
  }

  @ParameterizedTest
  @ValueSource(strings = {"production", "prod", "Staging", ""})
  void anyOtherEnvironmentName_countsAsProduction(String environment) {
    weak(environment).run(context -> assertThat(context).hasFailed());
  }

  private ApplicationContextRunner weak(String environment) {
    return production.withPropertyValues(
        "DEPLOY_ENVIRONMENT=" + environment,
        "dishpatch.security.turnstile.secret-key=" + TEST_SECRET,
        "dishpatch.security.turnstile.site-key=" + TEST_SITE,
        "dishpatch.security.platform-access.allowed-networks=",
        "spring.datasource.url=jdbc:postgresql://postgres:5432/dishpatch");
  }
}
