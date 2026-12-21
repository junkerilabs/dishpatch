package dev.manish.dishpatch.shared.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.DishpatchApplication;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfEnvironmentVariable;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * The application starts from the database settings a developer puts in {@code .env}, with no
 * service connection: migrations as the schema owner and the application as its own login
 * (KAN-209). Flyway takes the application's database URL, since it cannot derive a connection from
 * the timed data source.
 *
 * <p>Skipped where {@code SPRING_FLYWAY_URL} is exported, as the shared-database workflow does:
 * that variable names the migration URL itself, which is the setting this test runs without.
 */
@Testcontainers
@DisabledIfEnvironmentVariable(named = "SPRING_FLYWAY_URL", matches = ".+")
class LocalStartupIT {

  private static final String APP_PASSWORD = TestData.password();

  @Container
  static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer(PostgresContainerConfiguration.POSTGIS_IMAGE)
          .withEnv("APP_DB_USERNAME", PostgresContainerConfiguration.RUNTIME_LOGIN)
          .withEnv("APP_DB_PASSWORD", APP_PASSWORD)
          .withCopyFileToContainer(
              MountableFile.forHostPath("deploy/postgres/create-runtime-login.sh"),
              "/docker-entrypoint-initdb.d/10-create-runtime-login.sh");

  @Test
  void startsWithTheDatabaseSettingsFromTheEnvironment_andMigratesAsTheOwner() {
    try (ConfigurableApplicationContext context =
        new SpringApplicationBuilder(DishpatchApplication.class)
            .run(
                "--server.port=0",
                "--DATABASE_URL=%s".formatted(POSTGRES.getJdbcUrl()),
                "--DATABASE_USERNAME=%s".formatted(PostgresContainerConfiguration.RUNTIME_LOGIN),
                "--DATABASE_PASSWORD=%s".formatted(APP_PASSWORD),
                "--DATABASE_MIGRATION_USERNAME=%s".formatted(POSTGRES.getUsername()),
                "--DATABASE_MIGRATION_PASSWORD=%s".formatted(POSTGRES.getPassword()))) {
      JdbcClient jdbc = JdbcClient.create(context.getBean(DataSource.class));

      assertThat(context.getBean(Flyway.class).info().current()).isNotNull();
      assertThat(jdbc.sql("select current_user").query(String.class).single())
          .isEqualTo(PostgresContainerConfiguration.RUNTIME_LOGIN);
      assertThat(
              jdbc.sql("select tableowner from pg_tables where tablename = 'tenants'")
                  .query(String.class)
                  .single())
          .isEqualTo(POSTGRES.getUsername());
    }
  }
}
