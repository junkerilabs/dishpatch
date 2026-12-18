package dev.manish.dishpatch.shared.persistence;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * Builds the database connection from validated settings under the {@code prod} profile.
 *
 * <p>Spring Boot creates the data source from {@link JdbcConnectionDetails}. Supplying that bean
 * from {@link DeploymentDatabaseSettings} means the settings are validated before the data source,
 * the connection pool or Flyway exist. Other profiles use Boot's own details, which Testcontainers
 * replaces in tests.
 */
@Configuration(proxyBeanMethods = false)
@Profile("prod")
@EnableConfigurationProperties(DeploymentDatabaseSettings.class)
public class DeploymentDatabaseConfiguration {

  /**
   * The connection details Spring Boot builds the data source from.
   *
   * @param settings the validated deployment settings
   * @return the details for Boot's data source auto-configuration
   */
  @Bean
  JdbcConnectionDetails jdbcConnectionDetails(DeploymentDatabaseSettings settings) {
    return new JdbcConnectionDetails() {
      @Override
      public String getJdbcUrl() {
        return settings.url();
      }

      @Override
      public String getUsername() {
        return settings.username();
      }

      @Override
      public String getPassword() {
        return settings.password();
      }
    };
  }
}
