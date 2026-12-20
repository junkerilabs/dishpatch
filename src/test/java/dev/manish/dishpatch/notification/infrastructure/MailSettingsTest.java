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

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
          .withUserConfiguration(Settings.class);

  @Test
  void startup_withSender_succeeds() {
    runner
        .withPropertyValues(
            "dishpatch.mail.from-address=" + TestData.email(), "dishpatch.mail.from-name=Dishpatch")
        .run(context -> assertThat(context).hasNotFailed());
  }

  @Test
  void startup_withoutSenderAddress_fails() {
    runner
        .withPropertyValues("dishpatch.mail.from-address=", "dishpatch.mail.from-name=Dishpatch")
        .run(context -> assertThat(context).hasFailed());
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(MailSettings.class)
  static class Settings {}
}
