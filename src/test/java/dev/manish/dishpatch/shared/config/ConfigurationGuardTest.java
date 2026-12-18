package dev.manish.dishpatch.shared.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.mock.env.MockEnvironment;

class ConfigurationGuardTest {

  private static final String LONG_PASSWORD = "x".repeat(ConfigurationGuard.MIN_SECRET_LENGTH);

  @Test
  void problems_noProfile_isAccepted() {
    assertThat(ConfigurationGuard.problems(new MockEnvironment())).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"local", "test"})
  void problems_developmentProfile_isAcceptedWithoutDatabaseSettings(String profile) {
    MockEnvironment environment = new MockEnvironment();
    environment.setActiveProfiles(profile);

    assertThat(ConfigurationGuard.problems(environment)).isEmpty();
  }

  @Test
  void problems_unknownProfile_isRejected() {
    MockEnvironment environment = new MockEnvironment();
    environment.setActiveProfiles("production");

    assertThat(ConfigurationGuard.problems(environment))
        .containsExactly("Profile 'production' is not supported. Use one of: local, test, prod.");
  }

  @Test
  void problems_twoKnownProfiles_isRejected() {
    MockEnvironment environment = completeProd();
    environment.setActiveProfiles("local", "prod");

    assertThat(ConfigurationGuard.problems(environment))
        .containsExactly(
            "Only one of the local, test and prod profiles can be active, got [local, prod]");
  }

  @Test
  void problems_completeProd_isAccepted() {
    assertThat(ConfigurationGuard.problems(completeProd())).isEmpty();
  }

  @Test
  void problems_prodWithUnsetVariables_namesEachVariable() {
    MockEnvironment environment = new MockEnvironment();
    environment.setActiveProfiles("prod");
    environment.setProperty("spring.datasource.url", "${DATABASE_URL}");
    environment.setProperty("spring.datasource.username", "${DATABASE_USERNAME}");
    environment.setProperty("spring.datasource.password", "${DATABASE_PASSWORD}");

    assertThat(ConfigurationGuard.problems(environment))
        .containsExactly(
            "DATABASE_URL is not set.",
            "DATABASE_USERNAME is not set.",
            "DATABASE_PASSWORD is not set.");
  }

  @Test
  void problems_prodWithBlankValue_isRejected() {
    MockEnvironment environment = completeProd();
    environment.setProperty("spring.datasource.username", " ");

    assertThat(ConfigurationGuard.problems(environment))
        .containsExactly("DATABASE_USERNAME is not set.");
  }

  @ParameterizedTest
  @ValueSource(strings = {"short", "change-me", "CHANGE-ME", "fifteen-chars-x"})
  void problems_prodWithWeakPassword_isRejected(String password) {
    MockEnvironment environment = completeProd();
    environment.setProperty("spring.datasource.password", password);

    assertThat(ConfigurationGuard.problems(environment))
        .containsExactly(
            "DATABASE_PASSWORD is too weak: use a random value of at least 16 characters.");
  }

  @ParameterizedTest
  @ValueSource(strings = {"springdoc.api-docs.enabled", "springdoc.swagger-ui.enabled"})
  void problems_prodWithApiDocs_isRejected(String property) {
    MockEnvironment environment = completeProd();
    environment.setProperty(property, "true");

    assertThat(ConfigurationGuard.problems(environment))
        .containsExactly(property + " must be false under the prod profile.");
  }

  @Test
  void problems_severalProblems_areAllReported() {
    MockEnvironment environment = new MockEnvironment();
    environment.setActiveProfiles("prod");
    environment.setProperty("spring.datasource.password", "secret");
    environment.setProperty("springdoc.api-docs.enabled", "true");

    assertThat(ConfigurationGuard.problems(environment)).hasSize(4);
  }

  @Test
  void postProcessEnvironment_problems_throwsWithEachProblem() {
    MockEnvironment environment = new MockEnvironment();
    environment.setActiveProfiles("staging");
    ConfigurationGuard guard = new ConfigurationGuard();

    assertThatThrownBy(() -> guard.postProcessEnvironment(environment, new SpringApplication()))
        .isInstanceOfSatisfying(
            UnsafeConfigurationException.class,
            exception -> assertThat(exception.problems()).hasSize(1));
  }

  @Test
  void postProcessEnvironment_completeProd_doesNothing() {
    ConfigurationGuard guard = new ConfigurationGuard();
    MockEnvironment environment = completeProd();

    guard.postProcessEnvironment(environment, new SpringApplication());

    assertThat(environment.getActiveProfiles()).containsExactly("prod");
  }

  private static MockEnvironment completeProd() {
    MockEnvironment environment = new MockEnvironment();
    environment.setActiveProfiles("prod");
    environment.setProperty("spring.datasource.url", "jdbc:postgresql://db:5432/dishpatch");
    environment.setProperty("spring.datasource.username", "dishpatch_app");
    environment.setProperty("spring.datasource.password", LONG_PASSWORD);
    environment.setProperty("springdoc.api-docs.enabled", "false");
    return environment;
  }
}
