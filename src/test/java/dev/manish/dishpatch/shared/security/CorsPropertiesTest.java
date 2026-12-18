package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.context.annotation.Configuration;

class CorsPropertiesTest {

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(ValidationAutoConfiguration.class))
          .withUserConfiguration(Settings.class);

  @Test
  void bind_nothingConfigured_allowsNoOriginAndCachesPreflightForAnHour() {
    runner.run(context -> {
      CorsProperties properties = context.getBean(CorsProperties.class);
      assertThat(properties.allowedOrigins()).isEmpty();
      assertThat(properties.maxAge()).hasHours(1);
    });
  }

  @Test
  void bind_emptyVariable_allowsNoOrigin() {
    runner
        .withPropertyValues("dishpatch.cors.allowed-origins=")
        .run(context ->
            assertThat(context.getBean(CorsProperties.class).allowedOrigins()).isEmpty());
  }

  @Test
  void bind_commaSeparatedOrigins_keepsEach() {
    runner
        .withPropertyValues(
            "dishpatch.cors.allowed-origins=https://app.example.com,http://localhost:3000")
        .run(context ->
            assertThat(context.getBean(CorsProperties.class).allowedOrigins())
                .containsExactly("https://app.example.com", "http://localhost:3000"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "*",
        "https://*.example.com",
        "https://app.example.com/",
        "https://app.example.com/path",
        "HTTPS://APP.EXAMPLE.COM",
        "app.example.com",
        "null"
      })
  void bind_inexactOrigin_stopsStartup(String origin) {
    runner
        .withPropertyValues("dishpatch.cors.allowed-origins=" + origin)
        .run(context ->
            assertThat(context)
                .getFailure()
                .rootCause()
                .hasMessageContaining("must be an exact origin"));
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(CorsProperties.class)
  static class Settings {}
}
