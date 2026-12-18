package dev.manish.dishpatch.shared.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;
import org.springframework.core.io.support.SpringFactoriesLoader;

class UnsafeConfigurationFailureAnalyzerTest {

  @Test
  void analyze_unsafeConfiguration_listsEachProblemOnItsOwnLine() {
    UnsafeConfigurationException failure =
        new UnsafeConfigurationException(
            List.of("DATABASE_URL is not set.", "DATABASE_PASSWORD is not set."));

    FailureAnalysis analysis =
        new UnsafeConfigurationFailureAnalyzer()
            .analyze(new IllegalStateException("startup failed", failure));

    assertThat(analysis).isNotNull();
    assertThat(analysis.getDescription().lines())
        .containsExactly(
            "The application refused to start because of its configuration:",
            "  - DATABASE_URL is not set.",
            "  - DATABASE_PASSWORD is not set.");
    assertThat(analysis.getAction()).contains(".env.example");
    assertThat(analysis.getCause()).isSameAs(failure);
  }

  @Test
  void analyze_otherFailure_isLeftToOtherAnalyzers() {
    assertThat(new UnsafeConfigurationFailureAnalyzer().analyze(new IllegalStateException()))
        .isNull();
  }

  @Test
  void springFactories_registerTheGuardAndTheAnalyzer() throws IOException {
    assertThat(registered(EnvironmentPostProcessor.class))
        .contains(ConfigurationGuard.class.getName());
    assertThat(registered(FailureAnalyzer.class))
        .contains(UnsafeConfigurationFailureAnalyzer.class.getName());
  }

  /** Reads the class names every spring.factories file registers, without creating them. */
  private static List<String> registered(Class<?> type) throws IOException {
    List<String> names = new ArrayList<>();
    Enumeration<URL> files =
        UnsafeConfigurationFailureAnalyzerTest.class
            .getClassLoader()
            .getResources(SpringFactoriesLoader.FACTORIES_RESOURCE_LOCATION);
    for (URL file : Collections.list(files)) {
      Properties factories = new Properties();
      try (InputStream in = file.openStream()) {
        factories.load(in);
      }
      for (String name : factories.getProperty(type.getName(), "").split(",", -1)) {
        names.add(name.strip());
      }
    }
    return names;
  }
}
