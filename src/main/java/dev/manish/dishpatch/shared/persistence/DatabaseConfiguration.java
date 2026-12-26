package dev.manish.dishpatch.shared.persistence;

import dev.manish.dishpatch.shared.tenancy.TenantDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;
import net.ttddyy.dsproxy.support.ProxyDataSource;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
import org.springframework.util.StringUtils;

/**
 * Wraps the application's data source so every statement is timed and slow ones are logged, and
 * tells the migrations which login the application connects with.
 *
 * <p>The wrapper sits in front of the connection pool, so it sees statements from JPA, {@code
 * JdbcClient} and Flyway alike. The pool itself stays reachable through {@code unwrap}, which
 * health checks and metrics use. With a read replica configured (KAN-184), routing between the two
 * databases sits between the wrapper and the pool. Closest to the pool, {@link TenantDataSource}
 * tells the database which tenant each connection acts for (KAN-181).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(DatabaseProperties.class)
public class DatabaseConfiguration {

  /** Name the wrapper reports for the data source. */
  static final String DATA_SOURCE_NAME = "dishpatch";

  /** Flyway placeholder that migration V24 grants the application's table rights to. */
  static final String RUNTIME_ROLE_PLACEHOLDER = "runtime_role";

  /**
   * Wraps each data source bean in a proxy that times its statements.
   *
   * <p>The method is static so the post-processor is registered before the data source is created.
   * The properties are looked up lazily for the same reason.
   *
   * @param properties the database settings that hold the slow query threshold
   * @param replica the read replica, if there is one
   * @return a post-processor that wraps any data source not already wrapped
   */
  @Bean
  static BeanPostProcessor slowQueryLoggingDataSourcePostProcessor(
      ObjectProvider<DatabaseProperties> properties, ObjectProvider<ReadReplica> replica) {
    return new BeanPostProcessor() {
      @Override
      public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof DataSource dataSource && !(bean instanceof ProxyDataSource)) {
          DatabaseProperties settings = properties.getObject();
          DataSource primary = new TenantDataSource(dataSource);
          DataSource target =
              StringUtils.hasText(settings.replica().url())
                  ? withReplica(primary, replica)
                  : primary;
          return ProxyDataSourceBuilder.create(DATA_SOURCE_NAME, target)
              .listener(new SlowQueryListener(settings.slowQueryThreshold()))
              .build();
        }
        return bean;
      }
    };
  }

  /**
   * Sends reports to the replica. Spring's lazy proxy waits for a transaction's first statement to
   * take a connection, so it knows whether the transaction is read-only, and asks {@code reads} for
   * those. The replica is looked up at each use because it is built from the data source this
   * wraps.
   */
  private static DataSource withReplica(DataSource primary, ObjectProvider<ReadReplica> replica) {
    LazyConnectionDataSourceProxy routing = new LazyConnectionDataSourceProxy();
    routing.setTargetDataSource(primary);
    routing.setReadOnlyDataSource(
        new AbstractDataSource() {
          @Override
          public Connection getConnection() throws SQLException {
            Optional<Connection> connection =
                ReportScope.isReporting() ? replica.getObject().connection() : Optional.empty();
            return connection.isPresent() ? connection.get() : primary.getConnection();
          }

          @Override
          public Connection getConnection(String username, String password) throws SQLException {
            return primary.getConnection(username, password);
          }
        });
    // Known here, so the proxy need not open a connection at startup to ask.
    routing.setDefaultAutoCommit(true);
    routing.setDefaultTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
    return routing;
  }

  /**
   * Passes the application's database login to the migrations as {@code ${runtime_role}}.
   *
   * <p>Migrations run as the schema owner (KAN-209). Taking the name from the connection the
   * application really uses keeps the grants and the login from drifting apart.
   *
   * @param connection the details the application's data source is built from
   * @return a customizer that adds the placeholder to those already configured
   */
  @Bean
  FlywayConfigurationCustomizer runtimeLoginPlaceholder(JdbcConnectionDetails connection) {
    return configuration -> {
      String login = connection.getUsername();
      if (login == null || login.isBlank()) {
        throw new IllegalStateException("Set the application's database login (DATABASE_USERNAME)");
      }
      Map<String, String> placeholders = new HashMap<>(configuration.getPlaceholders());
      // V24 places the name inside a single-quoted SQL literal, so a quote in it is doubled.
      placeholders.put(RUNTIME_ROLE_PLACEHOLDER, login.replace("'", "''"));
      configuration.placeholders(placeholders);
    };
  }
}
