package dev.manish.dishpatch.shared.api;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;

class ApiDocsExposureCheckTest {

  @ParameterizedTest
  @ValueSource(strings = {"production", "Production", " PRODUCTION "})
  void production_withDocsOn_failsStartup(String deployment) {
    MockEnvironment environment = docs(true).withProperty("dishpatch.environment", deployment);

    assertThatThrownBy(() -> new ApiDocsExposureCheck(environment).afterPropertiesSet())
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("API_DOCS_ENABLED=false");
  }

  @Test
  void production_withOnlyTheUiOn_failsStartup() {
    MockEnvironment environment =
        new MockEnvironment()
            .withProperty("dishpatch.environment", "production")
            .withProperty("springdoc.api-docs.enabled", "false")
            .withProperty("springdoc.swagger-ui.enabled", "true");

    assertThatThrownBy(() -> new ApiDocsExposureCheck(environment).afterPropertiesSet())
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void production_withDocsSettingsMissing_failsStartupBecauseSpringdocDefaultsToOn() {
    MockEnvironment environment =
        new MockEnvironment().withProperty("dishpatch.environment", "production");

    assertThatThrownBy(() -> new ApiDocsExposureCheck(environment).afterPropertiesSet())
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void production_withDocsOff_starts() {
    MockEnvironment environment = docs(false).withProperty("dishpatch.environment", "production");

    assertThatCode(() -> new ApiDocsExposureCheck(environment).afterPropertiesSet())
        .doesNotThrowAnyException();
  }

  @ParameterizedTest
  @ValueSource(strings = {"staging", "local"})
  void otherEnvironments_withDocsOn_start(String deployment) {
    MockEnvironment environment = docs(true).withProperty("dishpatch.environment", deployment);

    assertThatCode(() -> new ApiDocsExposureCheck(environment).afterPropertiesSet())
        .doesNotThrowAnyException();
  }

  @Test
  void noEnvironmentSet_countsAsLocal() {
    assertThatCode(() -> new ApiDocsExposureCheck(docs(true)).afterPropertiesSet())
        .doesNotThrowAnyException();
  }

  private static MockEnvironment docs(boolean enabled) {
    return new MockEnvironment()
        .withProperty("springdoc.api-docs.enabled", String.valueOf(enabled))
        .withProperty("springdoc.swagger-ui.enabled", String.valueOf(enabled));
  }
}
