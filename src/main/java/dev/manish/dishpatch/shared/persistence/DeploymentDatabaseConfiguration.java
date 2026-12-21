package dev.manish.dishpatch.shared.persistence;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.flyway.autoconfigure.FlywayConnectionDetails;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * Builds the database connection from validated settings under the {@code prod} profile.
 *
 * <p>Spring Boot creates the data source from {@link JdbcConnectionDetails} and Flyway's connection
 * from {@link FlywayConnectionDetails}. Supplying those beans from validated settings means a
 * missing or weak value stops the application before the data source, the connection pool or Flyway
 * exist. The application connects with its own login and the migrations run as the schema owner
 * (KAN-209). Other profiles use Boot's own details, which Testcontainers replaces in tests.
 */
@Configuration(proxyBeanMethods = false)
@Profile("prod")
@EnableConfigurationProperties({
  DeploymentDatabaseSettings.class,
  DeploymentMigrationSettings.class
})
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

  /**
   * The connection Flyway runs the migrations over: the same database, as the schema owner.
   *
   * @param database the validated settings that name the database
   * @param migration the validated schema owner's login
   * @return the details for Boot's Flyway auto-configuration
   */
  @Bean
  FlywayConnectionDetails flywayConnectionDetails(
      DeploymentDatabaseSettings database, DeploymentMigrationSettings migration) {
    return new FlywayConnectionDetails() {
      @Override
      public String getJdbcUrl() {
        return database.url();
      }

      @Override
      public String getUsername() {
        return migration.user();
      }

      @Override
      public String getPassword() {
        return migration.password();
      }
    };
  }
}
