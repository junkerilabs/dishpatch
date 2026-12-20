package dev.manish.dishpatch.notification.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.TestData;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.context.annotation.Configuration;

class MailSettingsTest {

  private static final String KEY = "dishpatch.mail.settings-encryption-key=";
  private static final String SALT = "dishpatch.mail.settings-encryption-salt=";

  private final String fromAddress = TestData.email();
  private final String key = TestData.secret("", 32);
  private final String salt = TestData.hex(16);
  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
          .withUserConfiguration(Settings.class)
          .withPropertyValues(
              "dishpatch.mail.from-address=" + fromAddress, "dishpatch.mail.from-name=Dishpatch");

  @Test
  void startup_withKeyAndSalt_succeeds() {
    runner
        .withPropertyValues(KEY + key, SALT + salt)
        .run(context -> assertThat(context).hasNotFailed());
  }

  @Test
  void startup_withoutKeyOrSalt_fails() {
    runner.withPropertyValues(KEY, SALT).run(context -> assertThat(context).hasFailed());
  }

  @Test
  void startup_withPlaceholderSalt_fails() {
    runner
        .withPropertyValues(KEY + key, SALT + "replace-with-openssl-rand-hex-16")
        .run(context -> assertThat(context).hasFailed());
  }

  @Test
  void toString_leavesTheKeyAndSaltOut() {
    MailSettings settings = new MailSettings(fromAddress, "Dishpatch", key, salt, false);

    assertThat(settings.toString()).contains(fromAddress).doesNotContain(key).doesNotContain(salt);
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(MailSettings.class)
  static class Settings {}
}
