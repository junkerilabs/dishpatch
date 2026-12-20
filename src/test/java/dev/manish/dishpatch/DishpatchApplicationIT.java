package dev.manish.dishpatch;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.UserDetailsService;

@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class DishpatchApplicationIT {

  @Autowired private ApplicationContext context;
  @Autowired private DataSource dataSource;
  @Autowired private Flyway flyway;

  @Test
  void contextLoads_withTestDatabase_connectsToTheExpectedPostgresMajor() {
    String version =
        JdbcClient.create(dataSource).sql("show server_version").query(String.class).single();

    assertThat(version)
        .startsWith(String.format("%d.", PostgresContainerConfiguration.POSTGRES_MAJOR));
  }

  @Test
  void migrate_emptyDatabase_leavesNothingPendingAndEnablesPostgis() {
    assertThat(flyway.info().pending()).isEmpty();
    String postgis =
        JdbcClient.create(dataSource)
            .sql("select extversion from pg_extension where extname = 'postgis'")
            .query(String.class)
            .single();

    assertThat(postgis).isNotBlank();
  }

  @Test
  void contextLoads_withSecurityStarter_createsNoInMemoryUser() {
    assertThat(context.getBeanNamesForType(UserDetailsService.class)).isEmpty();
  }
}
