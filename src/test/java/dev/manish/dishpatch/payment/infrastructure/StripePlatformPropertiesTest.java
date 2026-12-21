package dev.manish.dishpatch.payment.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.context.annotation.Configuration;

/** The platform's Stripe settings are checked when the application starts (KAN-213). */
class StripePlatformPropertiesTest {

  private static final String PREFIX = "dishpatch.stripe.platform.";

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
          .withUserConfiguration(Settings.class)
          .withPropertyValues(
              PREFIX + "secret-key=sk_test_stub",
              PREFIX + "publishable-key=pk_test_stub",
              PREFIX + "webhook-secret=whsec_stub",
              PREFIX + "connect-webhook-secret=whsec_stub2");

  @Test
  void startsWithAllFour_andKeepsTheSecretsOutOfItsDescription() {
    runner.run(context -> {
      assertThat(context).hasNotFailed();
      StripePlatformProperties properties = context.getBean(StripePlatformProperties.class);
      assertThat(properties.live()).isFalse();
      assertThat(properties.toString())
          .contains("pk_test_stub")
          .doesNotContain("sk_test_stub")
          .doesNotContain("whsec_stub");
    });
  }

  @Test
  void refusesToStart_withoutTheSecretKey_namingIt() {
    runner
        .withPropertyValues(PREFIX + "secret-key=")
        .run(context ->
            assertThat(context)
                .getFailure()
                .rootCause()
                .hasMessageContaining("dishpatch.stripe.platform")
                .hasMessageContaining("secretKey"));
  }

  @Test
  void refusesToStart_withoutTheConnectWebhookSecret() {
    runner
        .withPropertyValues(PREFIX + "connect-webhook-secret=")
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void refusesToStart_withThePublishableKeyAsTheSecretKey() {
    runner
        .withPropertyValues(PREFIX + "secret-key=pk_test_stub")
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void refusesToStart_whenOneKeyIsLiveAndOneIsTest() {
    runner
        .withPropertyValues(PREFIX + "publishable-key=pk_live_stub")
        .run(context ->
            assertThat(context)
                .getFailure()
                .rootCause()
                .hasMessageContaining("both be test keys or both live keys"));
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(StripePlatformProperties.class)
  static class Settings {}
}
