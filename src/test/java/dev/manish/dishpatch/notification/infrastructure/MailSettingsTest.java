package dev.manish.dishpatch.notification.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.context.annotation.Configuration;

class MailSettingsTest {

  private static final String KEY = "dishpatch.mail.settings-encryption-key=";
  private static final String SALT = "dishpatch.mail.settings-encryption-salt=";

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
          .withUserConfiguration(Settings.class)
          .withPropertyValues(
              "dishpatch.mail.from-address=no-reply@dishpatch.test",
              "dishpatch.mail.from-name=Dishpatch");

  @Test
  void startup_withKeyAndSalt_succeeds() {
    runner
        .withPropertyValues(KEY + "k".repeat(32), SALT + "0123456789abcdef")
        .run(context -> assertThat(context).hasNotFailed());
  }

  @Test
  void startup_withoutKeyOrSalt_fails() {
    runner.withPropertyValues(KEY, SALT).run(context -> assertThat(context).hasFailed());
  }

  @Test
  void startup_withPlaceholderSalt_fails() {
    runner
        .withPropertyValues(KEY + "k".repeat(32), SALT + "replace-with-openssl-rand-hex-16")
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void toString_leavesTheKeyAndSaltOut() {
    MailSettings settings =
        new MailSettings(
            "no-reply@dishpatch.test", "Dishpatch", "k".repeat(32), "0123456789abcdef", false);

    assertThat(settings.toString())
        .contains("no-reply@dishpatch.test")
        .doesNotContain("k".repeat(32))
        .doesNotContain("0123456789abcdef");
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(MailSettings.class)
  static class Settings {}
}
