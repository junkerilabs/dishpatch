package dev.manish.dishpatch.shared.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.DishpatchApplication;
import dev.manish.dishpatch.support.TestData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class DeploymentDatabaseSettingsTest {

  // Long enough to pass the size check.
  private static final String LONG_PASSWORD = TestData.password();

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner().withUserConfiguration(DeploymentDatabaseConfiguration.class);

  /** Starts the real application, which must stop before it opens a database connection. */
  @Test
  void prodStartup_missingUrlAndShortPassword_refusesToStart(CapturedOutput output) {
    assertThatThrownBy(() ->
            new SpringApplicationBuilder(DishpatchApplication.class)
                .web(WebApplicationType.NONE)
                .run(
                    "--spring.profiles.active=prod",
                    // Set empty here so a DATABASE_URL exported in the shell cannot fill it.
                    "--spring.datasource.url=",
                    "--spring.datasource.username=dishpatch",
                    "--spring.datasource.password=weakpass1")
                .close())
        .hasRootCauseInstanceOf(BindValidationException.class)
        .rootCause()
        .hasMessageContaining("spring.datasource.url")
        .hasMessageContaining("spring.datasource.password");
    assertThat(output).contains("APPLICATION FAILED TO START").doesNotContain("weakpass1");
  }

  @Test
  void prod_completeSettings_supplyTheConnectionDetails() {
    runner
        .withPropertyValues(
            "spring.profiles.active=prod",
            "spring.datasource.url=jdbc:postgresql://db:5432/dishpatch",
            "spring.datasource.username=dishpatch",
            "spring.datasource.password=" + LONG_PASSWORD)
        .run(context -> {
          JdbcConnectionDetails details = context.getBean(JdbcConnectionDetails.class);
          assertThat(details.getJdbcUrl()).isEqualTo("jdbc:postgresql://db:5432/dishpatch");
          assertThat(details.getUsername()).isEqualTo("dishpatch");
          assertThat(details.getPassword()).isEqualTo(LONG_PASSWORD);
        });
  }

  @Test
  void prod_blankUsername_fails() {
    runner
        .withPropertyValues(
            "spring.profiles.active=prod",
            "spring.datasource.url=jdbc:postgresql://db:5432/dishpatch",
            "spring.datasource.username= ",
            "spring.datasource.password=" + LONG_PASSWORD)
        .run(context ->
            assertThat(context)
                .getFailure()
                .rootCause()
                .isInstanceOf(BindValidationException.class)
                .hasMessageContaining("spring.datasource.username"));
  }

  @Test
  void otherProfiles_leaveTheConnectionToSpringBoot() {
    runner.run(context -> assertThat(context).doesNotHaveBean(JdbcConnectionDetails.class));
  }

  @Test
  void toString_leavesOutThePassword() {
    DeploymentDatabaseSettings settings =
        new DeploymentDatabaseSettings("jdbc:postgresql://db/d", "app", LONG_PASSWORD);

    assertThat(settings.toString()).doesNotContain(LONG_PASSWORD).contains("app");
  }
}
