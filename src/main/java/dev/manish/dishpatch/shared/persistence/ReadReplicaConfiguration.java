package dev.manish.dishpatch.shared.persistence;

import com.zaxxer.hikari.HikariDataSource;
import dev.manish.dishpatch.shared.persistence.ReadReplicaConfiguration.ReplicaConfigured;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.TimeGauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.springframework.aop.Advisor;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.annotation.AnnotationMatchingPointcut;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;
import org.springframework.core.Ordered;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.util.StringUtils;

/**
 * Sets up the read replica when {@code DATABASE_REPLICA_URL} names one (KAN-184). Without it none
 * of this exists and every transaction uses the one database. {@link DatabaseConfiguration} puts
 * the routing in front of the application's data source.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(ReplicaConfigured.class)
@EnableScheduling
public class ReadReplicaConfiguration {

  /**
   * The replica. It is deliberately not a {@link DataSource} bean: Spring Boot would add it to the
   * database health check, and a replica outage would take the application out of rotation.
   *
   * @param dataSource the application's data source
   * @param properties the replica's settings
   * @return the replica and its lag check
   * @throws SQLException if the application's data source is not a Hikari pool
   */
  @Bean
  ReadReplica readReplica(DataSource dataSource, DatabaseProperties properties)
      throws SQLException {
    return new ReadReplica(dataSource.unwrap(HikariDataSource.class), properties.replica());
  }

  /**
   * Marks reports as such before their transaction starts.
   *
   * @return the advisor for {@link ReportTransaction} methods
   */
  @Bean
  @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
  static Advisor reportScopeAdvisor() {
    DefaultPointcutAdvisor advisor =
        new DefaultPointcutAdvisor(
            AnnotationMatchingPointcut.forMethodAnnotation(ReportTransaction.class),
            new ReportScope());
    advisor.setOrder(Ordered.HIGHEST_PRECEDENCE);
    return advisor;
  }

  /**
   * The replica's lag, and whether reports use it, for the alert.
   *
   * @param replica the replica
   * @return the gauges; the lag is not a number while it is unknown
   */
  @Bean
  MeterBinder readReplicaMetrics(ReadReplica replica) {
    return registry -> {
      TimeGauge.builder(
              "dishpatch.database.replica.lag",
              replica,
              TimeUnit.MILLISECONDS,
              source -> source.lag().map(lag -> (double) lag.toMillis()).orElse(Double.NaN))
          .description("How far the read replica was behind the primary at the last check")
          .register(registry);
      Gauge.builder(
              "dishpatch.database.replica.usable", replica, source -> source.isUsable() ? 1 : 0)
          .description("1 while reports read from the replica, 0 while they read the primary")
          .register(registry);
      replica.pool().setMetricRegistry(registry);
    };
  }

  /**
   * Shows the replica in the health endpoint. An unfit replica is {@code UNKNOWN}, which leaves the
   * application's own status alone: reports then read the primary, so nothing is down.
   *
   * @param replica the replica
   * @return the indicator
   */
  @Bean
  HealthIndicator readReplicaHealthIndicator(ReadReplica replica) {
    return () -> {
      Health.Builder health = replica.isUsable() ? Health.up() : Health.unknown();
      return health
          .withDetail("lag", replica.lag().map(Duration::toString).orElse("unknown"))
          .build();
    };
  }

  /** Whether a replica's URL is set. An empty variable, as Compose passes it, counts as unset. */
  static final class ReplicaConfigured implements Condition {

    static final String URL = "dishpatch.database.replica.url";

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
      return StringUtils.hasText(context.getEnvironment().getProperty(URL));
    }
  }
}
