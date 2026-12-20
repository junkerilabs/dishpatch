package dev.manish.dishpatch.shared.persistence;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * The connection settings a deployment must supply. Under the {@code prod} profile they have no
 * development defaults, so a missing or weak value fails binding and the application stops before
 * it opens a connection or runs a migration.
 *
 * @param url JDBC URL of the database ({@code DATABASE_URL})
 * @param username account the application connects with ({@code DATABASE_USERNAME})
 * @param password that account's password ({@code DATABASE_PASSWORD}), at least 16 characters
 */
@Validated
@ConfigurationProperties("spring.datasource")
public record DeploymentDatabaseSettings(
    @NotBlank String url, @NotBlank String username, @NotBlank @Size(min = 16) String password) {

  @Override
  public String toString() {
    return "DeploymentDatabaseSettings[url=%s, username=%s]".formatted(url, username);
  }
}
