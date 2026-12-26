package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.security.AccessTokenProperties.PrivateKeys;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestKeys;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.context.annotation.Configuration;

class AccessTokenPropertiesTest {

  private static final String CUSTOMER = TestData.secret("", 40);
  private static final String STAFF = TestData.secret("", 40);
  private static final String OPERATOR = TestData.secret("", 40);
  private static final String PRIVATE_KEY = TestKeys.rsa(2048);

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
          .withUserConfiguration(Settings.class)
          .withPropertyValues(
              "dishpatch.security.access-tokens.issuer=https://api.test.invalid",
              "dishpatch.security.access-tokens.customer-keys=" + CUSTOMER,
              "dishpatch.security.access-tokens.staff-keys=" + STAFF,
              "dishpatch.security.access-tokens.operator-keys=" + OPERATOR);

  @Test
  void bind_allSet_keepsKeysAndDefaultsTheLifetime() {
    runner.run(context -> {
      AccessTokenProperties properties = context.getBean(AccessTokenProperties.class);
      assertThat(properties.timeToLive()).isEqualTo(Duration.ofMinutes(15));
      assertThat(properties.keys(TokenAudience.CUSTOMER)).containsExactly(CUSTOMER);
      assertThat(properties.keys(TokenAudience.STAFF)).containsExactly(STAFF);
      assertThat(properties.keys(TokenAudience.OPERATOR)).containsExactly(OPERATOR);
    });
  }

  @Test
  void bind_commaSeparatedKeys_keepsTheOrder() {
    String newer = TestData.secret("", 40);
    runner
        .withPropertyValues(
            "dishpatch.security.access-tokens.customer-keys=" + newer + "," + CUSTOMER)
        .run(context ->
            assertThat(context.getBean(AccessTokenProperties.class).customerKeys())
                .containsExactly(newer, CUSTOMER));
  }

  @Test
  void bind_missingKeys_stopsStartup() {
    runner
        .withPropertyValues("dishpatch.security.access-tokens.staff-keys=")
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void bind_shortKey_stopsStartup() {
    runner
        .withPropertyValues("dishpatch.security.access-tokens.operator-keys=too-short")
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void bind_keySharedByTwoAudiences_stopsStartup() {
    runner
        .withPropertyValues("dishpatch.security.access-tokens.staff-keys=" + CUSTOMER)
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void bind_privateKeyAndNoSecret_isEnoughForTheAudience() {
    runner
        .withPropertyValues(
            "dishpatch.security.access-tokens.staff-keys=",
            "dishpatch.security.access-tokens.private-keys.staff=" + PRIVATE_KEY)
        .run(context -> {
          AccessTokenProperties properties = context.getBean(AccessTokenProperties.class);
          assertThat(properties.keys(TokenAudience.STAFF)).isEmpty();
          assertThat(properties.privateKeys().of(TokenAudience.STAFF)).containsExactly(PRIVATE_KEY);
          assertThat(properties.privateKeys().of(TokenAudience.CUSTOMER)).isEmpty();
        });
  }

  @Test
  void bind_privateKeySharedByTwoAudiences_stopsStartup() {
    runner
        .withPropertyValues(
            "dishpatch.security.access-tokens.private-keys.staff=" + PRIVATE_KEY,
            "dishpatch.security.access-tokens.private-keys.customer=" + PRIVATE_KEY)
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void bind_missingIssuer_stopsStartup() {
    runner
        .withPropertyValues("dishpatch.security.access-tokens.issuer=")
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void bind_lifetimeOverAnHour_stopsStartup() {
    runner
        .withPropertyValues("dishpatch.security.access-tokens.time-to-live=2h")
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void toString_anyProperties_leavesTheKeysOut() {
    AccessTokenProperties properties =
        new AccessTokenProperties(
            "https://api.test.invalid",
            Duration.ofMinutes(15),
            List.of(CUSTOMER),
            List.of(STAFF),
            List.of(OPERATOR),
            Duration.ofMinutes(5),
            Duration.ofMinutes(2),
            new PrivateKeys(List.of(PRIVATE_KEY), null, null));

    assertThat(properties.toString() + properties.privateKeys())
        .doesNotContain(PRIVATE_KEY)
        .doesNotContain(CUSTOMER)
        .doesNotContain(STAFF)
        .doesNotContain(OPERATOR);
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(AccessTokenProperties.class)
  static class Settings {}
}
