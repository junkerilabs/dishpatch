package dev.manish.dishpatch;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import org.springframework.boot.SpringApplication;

/**
 * Runs the application against a throwaway PostgreSQL container: {@code ./mvnw
 * spring-boot:test-run} for a quick local run, and the build's OpenAPI export.
 */
public final class TestDishpatchApplication {

  private TestDishpatchApplication() {}

  /**
   * Starts the application with the test database.
   *
   * @param args command-line arguments passed to Spring Boot
   */
  public static void main(String[] args) {
    SpringApplication.from(DishpatchApplication::main)
        .with(PostgresContainerConfiguration.class)
        .run(args);
  }
}
