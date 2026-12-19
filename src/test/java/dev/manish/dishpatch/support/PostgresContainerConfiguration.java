package dev.manish.dishpatch.support;

import java.util.UUID;
import org.springframework.boot.flyway.autoconfigure.FlywayConnectionDetails;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/**
 * Starts PostgreSQL with PostGIS for integration tests and wires it into Spring the way every
 * deployment is wired (KAN-209): Flyway migrates as the container's superuser, which owns the
 * schema, and the application connects as a separate login that can only read and write rows.
 *
 * <p>The login is created by the same script the Compose files use, so the tests exercise it too.
 * The image tag is pinned to the same PostgreSQL major version as every other environment.
 */
@TestConfiguration(proxyBeanMethods = false)
public class PostgresContainerConfiguration {

  /** PostgreSQL 17 with PostGIS, the version used locally, in CI and on the hosted database. */
  public static final DockerImageName POSTGIS_IMAGE =
      DockerImageName.parse("postgis/postgis:17-3.5").asCompatibleSubstituteFor("postgres");

  /** The login the application connects with in tests. */
  public static final String RUNTIME_LOGIN = "dishpatch_app";

  /** That login's password, new for each run of the throwaway container. */
  private static final String RUNTIME_PASSWORD = UUID.randomUUID().toString();

  @Bean
  @ServiceConnection(type = FlywayConnectionDetails.class)
  PostgreSQLContainer postgresContainer() {
    return new PostgreSQLContainer(POSTGIS_IMAGE)
        .withEnv("APP_DB_USERNAME", RUNTIME_LOGIN)
        .withEnv("APP_DB_PASSWORD", RUNTIME_PASSWORD)
        .withCopyFileToContainer(
            MountableFile.forHostPath("deploy/postgres/create-runtime-login.sh"),
            "/docker-entrypoint-initdb.d/10-create-runtime-login.sh");
  }

  /**
   * The application's connection: the container's database, as the runtime login.
   *
   * @param postgres the running container
   * @return the details Spring Boot builds the application's data source from
   */
  @Bean
  JdbcConnectionDetails runtimeLoginConnectionDetails(PostgreSQLContainer postgres) {
    return new JdbcConnectionDetails() {
      @Override
      public String getJdbcUrl() {
        return postgres.getJdbcUrl();
      }

      @Override
      public String getUsername() {
        return RUNTIME_LOGIN;
      }

      @Override
      public String getPassword() {
        return RUNTIME_PASSWORD;
      }
    };
  }
}
