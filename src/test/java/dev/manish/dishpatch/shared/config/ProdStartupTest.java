package dev.manish.dishpatch.shared.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.DishpatchApplication;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

/**
 * Starts the real application under the prod profile. The guard runs before any bean exists, so
 * these tests need no database.
 */
class ProdStartupTest {

  @Test
  void run_prodWithoutDatabaseSettings_refusesToStart() {
    assertThatThrownBy(() ->
            start(
                "--spring.profiles.active=prod",
                "--spring.datasource.url=",
                "--spring.datasource.password=short"))
        .isInstanceOfSatisfying(
            UnsafeConfigurationException.class,
            failure ->
                assertThat(failure.problems())
                    .contains(
                        "DATABASE_URL is not set.",
                        "DATABASE_PASSWORD is too weak: use a random value of at least 16"
                            + " characters."));
  }

  @Test
  void run_prodWithApiDocsSwitchedOn_refusesToStart() {
    assertThatThrownBy(
            () -> start("--spring.profiles.active=prod", "--springdoc.swagger-ui.enabled=true"))
        .isInstanceOfSatisfying(
            UnsafeConfigurationException.class,
            failure ->
                assertThat(failure.problems())
                    .contains(
                        "springdoc.swagger-ui.enabled must be false under the prod profile."));
  }

  @Test
  void run_unknownProfile_refusesToStart() {
    assertThatThrownBy(() -> start("--spring.profiles.active=staging"))
        .isInstanceOf(UnsafeConfigurationException.class)
        .hasMessageContaining("Profile 'staging' is not supported");
  }

  private static void start(String... args) {
    new SpringApplicationBuilder(DishpatchApplication.class)
        .web(WebApplicationType.NONE)
        .run(args)
        .close();
  }
}
