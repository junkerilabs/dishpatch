package dev.manish.dishpatch.support;

import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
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
 * The image tag is pinned to the same PostgreSQL major version as the shared integration database.
 *
 * <p>With {@code dishpatch.test.external-database=true} no container starts: the tests use the
 * database the application's own settings name ({@code DATABASE_URL} and the login variables), as
 * the Aiven integration workflow does. Migrations still run as the owner and the app as its login.
 */
@TestConfiguration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty(
    name = "dishpatch.test.external-database",
    havingValue = false,
    matchIfMissing = true)
public class PostgresContainerConfiguration {

  /**
   * The PostgreSQL major version every test database runs: this container on pull requests and the
   * shared Aiven database after merges. {@code DishpatchApplicationIT} checks it on both.
   */
  public static final int POSTGRES_MAJOR = 18;

  /** PostgreSQL with PostGIS, on {@link #POSTGRES_MAJOR}. */
  public static final DockerImageName POSTGIS_IMAGE =
      DockerImageName.parse(String.format("postgis/postgis:%d-3.7", POSTGRES_MAJOR))
          .asCompatibleSubstituteFor("postgres");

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
