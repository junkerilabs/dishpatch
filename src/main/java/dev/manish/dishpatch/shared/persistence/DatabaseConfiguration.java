package dev.manish.dishpatch.shared.persistence;

import javax.sql.DataSource;
import net.ttddyy.dsproxy.support.ProxyDataSource;
import net.ttddyy.dsproxy.support.ProxyDataSourceBuilder;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wraps the application's data source so every statement is timed and slow ones are logged.
 *
 * <p>The wrapper sits in front of the connection pool, so it sees statements from JPA, {@code
 * JdbcClient} and Flyway alike. The pool itself stays reachable through {@code unwrap}, which
 * health checks and metrics use.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(DatabaseProperties.class)
public class DatabaseConfiguration {

  /** Name the wrapper reports for the data source. */
  static final String DATA_SOURCE_NAME = "dishpatch";

  @Bean
  static BeanPostProcessor slowQueryLoggingDataSourcePostProcessor(
      ObjectProvider<DatabaseProperties> properties) {
    return new BeanPostProcessor() {
      @Override
      public Object postProcessAfterInitialization(Object bean, String beanName) {
        if (bean instanceof DataSource dataSource && !(bean instanceof ProxyDataSource)) {
          return ProxyDataSourceBuilder.create(DATA_SOURCE_NAME, dataSource)
              .listener(new SlowQueryListener(properties.getObject().slowQueryThreshold()))
              .build();
        }
        return bean;
      }
    };
  }
}
