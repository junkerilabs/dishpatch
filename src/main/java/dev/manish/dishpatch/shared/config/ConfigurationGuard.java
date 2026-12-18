package dev.manish.dishpatch.shared.config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;

/**
 * Checks the environment before any bean is created, so the application never starts, migrates the
 * database or serves a request with configuration that is missing or unsafe.
 *
 * <p>Every run checks the active profiles. The {@code prod} profile, used for staging and
 * production, also requires the settings that have development defaults to come from the
 * environment, rejects weak or placeholder secrets and refuses the API documentation endpoints.
 */
public final class ConfigurationGuard implements EnvironmentPostProcessor, Ordered {

  /** The profile for staging and production. */
  public static final String PROD = "prod";

  /** The only profiles the application accepts: local development, tests and deployments. */
  public static final Set<String> PROFILES = Set.of("local", "test", PROD);

  /** Shortest database password accepted under the prod profile. */
  public static final int MIN_SECRET_LENGTH = 16;

  private static final List<Required> REQUIRED_IN_PROD =
      List.of(
          new Required("spring.datasource.url", "DATABASE_URL"),
          new Required("spring.datasource.username", "DATABASE_USERNAME"),
          new Required("spring.datasource.password", "DATABASE_PASSWORD"));

  private static final List<String> DISABLED_IN_PROD =
      List.of("springdoc.api-docs.enabled", "springdoc.swagger-ui.enabled");

  /** Values copied from example files that must never reach a deployment. */
  private static final Set<String> PLACEHOLDER_SECRETS =
      Set.of("change-me", "changeme", "password", "secret", "dishpatch");

  @Override
  public void postProcessEnvironment(
      ConfigurableEnvironment environment, SpringApplication application) {
    List<String> problems = problems(environment);
    if (!problems.isEmpty()) {
      throw new UnsafeConfigurationException(problems);
    }
  }

  /** Runs after the configuration files are loaded, so profiles and values are final. */
  @Override
  public int getOrder() {
    return ConfigDataEnvironmentPostProcessor.ORDER + 1;
  }

  /**
   * Lists every configuration problem, so one failed start shows all of them at once.
   *
   * @param environment the application environment
   * @return the problems, empty when the configuration is acceptable
   */
  static List<String> problems(Environment environment) {
    List<String> problems = new ArrayList<>();
    List<String> active = Arrays.asList(environment.getActiveProfiles());
    for (String profile : active) {
      if (!PROFILES.contains(profile)) {
        problems.add("Profile '" + profile + "' is not supported. Use one of: local, test, prod.");
      }
    }
    if (active.stream().filter(PROFILES::contains).count() > 1) {
      problems.add("Only one of the local, test and prod profiles can be active, got " + active);
    }
    if (active.contains(PROD)) {
      problems.addAll(prodProblems(environment));
    }
    return problems;
  }

  /**
   * Checks the settings that must come from the environment in staging and production.
   *
   * @param environment the application environment
   * @return the problems found
   */
  private static List<String> prodProblems(Environment environment) {
    List<String> problems = new ArrayList<>();
    for (Required required : REQUIRED_IN_PROD) {
      String value = resolve(environment, required.property());
      if (value == null || value.isBlank()) {
        problems.add(required.variable() + " is not set.");
      }
    }
    String password = resolve(environment, "spring.datasource.password");
    if (password != null && !password.isBlank() && isWeak(password)) {
      problems.add(
          "DATABASE_PASSWORD is too weak: use a random value of at least "
              + MIN_SECRET_LENGTH
              + " characters.");
    }
    for (String property : DISABLED_IN_PROD) {
      if (environment.getProperty(property, Boolean.class, false)) {
        problems.add(property + " must be false under the prod profile.");
      }
    }
    return problems;
  }

  /**
   * Reads a property whose value may point at an environment variable that is not set.
   *
   * @return the value, or null when it is missing or refers to a missing variable
   */
  private static String resolve(Environment environment, String property) {
    try {
      return environment.getProperty(property);
    } catch (IllegalArgumentException unresolvedPlaceholder) {
      return null;
    }
  }

  /**
   * Whether a secret is too short or a value copied from an example file.
   *
   * @param secret the configured value
   * @return true when it must not be used in a deployment
   */
  private static boolean isWeak(String secret) {
    return secret.length() < MIN_SECRET_LENGTH
        || PLACEHOLDER_SECRETS.contains(secret.toLowerCase(Locale.ROOT));
  }

  /**
   * A setting that has a development default and must come from the environment in prod.
   *
   * @param property the Spring property
   * @param variable the environment variable operators set
   */
  private record Required(String property, String variable) {}
}
