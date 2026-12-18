package dev.manish.dishpatch.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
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
      assertThat(origins(context)).isEmpty();
      assertThat(context.getBean(CorsProperties.class).maxAge()).hasHours(1);
    });
  }

  @Test
  void bind_emptyVariable_allowsNoOrigin() {
    runner
        .withPropertyValues("dishpatch.cors.allowed-origins=")
        .run(context -> assertThat(origins(context)).isEmpty());
  }

  @Test
  void bind_commaSeparatedOrigins_keepsEach() {
    runner
        .withPropertyValues(
            "dishpatch.cors.allowed-origins=https://app.example.com,http://localhost:3000,"
                + "http://[::1]:3000,http://127.0.0.1:8080")
        .run(context ->
            assertThat(origins(context))
                .containsExactly(
                    "https://app.example.com",
                    "http://localhost:3000",
                    "http://[::1]:3000",
                    "http://127.0.0.1:8080"));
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
        "http://[::1",
        "http://[::1]/path",
        "http://[:::]:3000",
        "https://app.example.com:99999",
        "https://app.example.com:0",
        "http://-app.example.com",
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

  /**
   * Reads the bound origins. The analyzer flags any read of an allowed-origins list as permitting
   * every origin; here it only checks what was bound.
   */
  private static List<String> origins(AssertableApplicationContext context) {
    return context.getBean(CorsProperties.class).allowedOrigins(); // skipcq: JAVA-S1000
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(CorsProperties.class)
  static class Settings {}
}
