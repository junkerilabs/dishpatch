package dev.manish.dishpatch.support;

import com.github.kagkarlsson.scheduler.Scheduler;
import javax.sql.DataSource;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.flyway.autoconfigure.FlywayConnectionDetails;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationInitializer;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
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
 * Test contexts then share that database, one at a time (the workflow keeps one cached context), so
 * each context empties the background-task queue it inherits, as a new container would.
 *
 * <p>Every context's background-task scheduler stops polling while the test framework has that
 * context paused, so on a shared database only the context in use runs queued tasks.
 */
@TestConfiguration(proxyBeanMethods = false)
public class PostgresContainerConfiguration {

  /** Set to {@code true} to use the configured database instead of a container. */
  static final String EXTERNAL_DATABASE = "dishpatch.test.external-database";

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
  private static final String RUNTIME_PASSWORD = TestData.password();

  @Bean
  @ServiceConnection(type = FlywayConnectionDetails.class)
  @ConditionalOnBooleanProperty(
      name = EXTERNAL_DATABASE,
      havingValue = false,
      matchIfMissing = true)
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
  @ConditionalOnBooleanProperty(
      name = EXTERNAL_DATABASE,
      havingValue = false,
      matchIfMissing = true)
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

  /**
   * Test cleanup as the schema owner. The application's login may not delete tenants, operators,
   * orders or the other protected rows (KAN-288), so a test that removes what it created does so as
   * the owner, never by widening the application's rights.
   *
   * @param jdbc a client connected as the schema owner
   */
  public record SchemaOwner(JdbcClient jdbc) {}

  /**
   * The schema owner's client, for test cleanup.
   *
   * @param owner the migrations' connection details
   * @return cleanup access as the schema owner
   */
  @Bean
  SchemaOwner schemaOwner(FlywayConnectionDetails owner) {
    return new SchemaOwner(
        JdbcClient.create(
            new DriverManagerDataSource(
                owner.getJdbcUrl(), owner.getUsername(), owner.getPassword())));
  }

  /**
   * On a shared database, drops the background tasks an earlier test context queued, so this
   * context's scheduler does not send their mail to this context's test mail server. Runs after the
   * migrations and before the scheduler starts, which waits for the context to be ready.
   *
   * @param migrations the finished migrations, so the task table exists
   * @param dataSource the application's data source
   * @return a bean that empties the task table when it is initialized
   */
  @Bean
  @ConditionalOnBooleanProperty(name = EXTERNAL_DATABASE)
  InitializingBean emptyInheritedTaskQueue(
      FlywayMigrationInitializer migrations, DataSource dataSource) {
    return () -> JdbcClient.create(dataSource).sql("delete from scheduled_tasks").update();
  }

  /**
   * Pauses this context's background-task scheduler whenever the test framework pauses the context.
   *
   * <p>Spring keeps finished test contexts cached and pauses the ones not in use, which stops their
   * pausable lifecycle beans. db-scheduler's scheduler is not one, so without this a cached context
   * keeps polling and, on a shared database, claims tasks another context queued and runs them
   * without that context's stubs. Pausing only stops polling: a task already running finishes, and
   * the scheduler resumes when the context is used again.
   *
   * @param scheduler the context's scheduler, if it has one
   * @return the lifecycle bean the test framework pauses and restarts with the context
   */
  @Bean
  SmartLifecycle pauseSchedulerWithContext(ObjectProvider<Scheduler> scheduler) {
    return new SmartLifecycle() {
      private volatile boolean running;

      @Override
      public void start() {
        scheduler.ifAvailable(Scheduler::resume);
        running = true;
      }

      @Override
      public void stop() {
        scheduler.ifAvailable(Scheduler::pause);
        running = false;
      }

      @Override
      public boolean isRunning() {
        return running;
      }
    };
  }
}
