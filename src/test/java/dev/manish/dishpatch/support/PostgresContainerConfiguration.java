package dev.manish.dishpatch.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Starts PostgreSQL with PostGIS for integration tests and wires it into the Spring datasource.
 *
 * <p>The image tag is pinned to the same PostgreSQL major version as every other environment.
 */
@TestConfiguration(proxyBeanMethods = false)
public class PostgresContainerConfiguration {

  /** PostgreSQL 17 with PostGIS, the version used locally, in CI and on the hosted database. */
  public static final DockerImageName POSTGIS_IMAGE =
      DockerImageName.parse("postgis/postgis:17-3.5").asCompatibleSubstituteFor("postgres");

  @Bean
  @ServiceConnection
  PostgreSQLContainer<?> postgresContainer() {
    return new PostgreSQLContainer<>(POSTGIS_IMAGE);
  }
}
