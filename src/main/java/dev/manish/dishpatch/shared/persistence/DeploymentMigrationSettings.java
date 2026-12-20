package dev.manish.dishpatch.shared.persistence;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The schema owner's login, which runs the migrations, as a deployment must supply it. The
 * application itself connects with the separate login in {@link DeploymentDatabaseSettings}
 * (KAN-209). Under the {@code prod} profile a missing or weak value stops the application before
 * any migration runs.
 *
 * @param user the schema owner ({@code DATABASE_MIGRATION_USERNAME})
 * @param password its password ({@code DATABASE_MIGRATION_PASSWORD}), at least 16 characters
 */
@Validated
@ConfigurationProperties("spring.flyway")
public record DeploymentMigrationSettings(
    @NotBlank String user, @NotBlank @Size(min = 16) String password) {

  @Override
  public String toString() {
    return "DeploymentMigrationSettings[user=%s]".formatted(user);
  }
}
