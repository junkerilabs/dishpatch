package dev.manish.dishpatch.shared.health;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.endpoint.web.PathMappedEndpoints;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

class HealthEndpointsIT {

  private static final String UP = "{\"status\":\"UP\"}";

  /** The overall health also names the probe groups, which say nothing about the system. */
  private static final String GROUPS = "\"groups\":[\"liveness\",\"readiness\"],";

  @Nested
  @SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
  @Import(PostgresContainerConfiguration.class)
  // JUnit runs @Nested tests only in non-static inner classes, so this cannot be static.
  // skipcq: JAVA-W1019
  class WithDatabase {

    @LocalServerPort private int port;
    @Autowired private ApplicationContext context;
    @Autowired private PathMappedEndpoints endpoints;

    @Test
    void probes_databaseUp_answerUpWithStatusOnly() throws Exception {
      for (String path :
          new String[] {
            "/livez", "/readyz", "/actuator/health/liveness", "/actuator/health/readiness"
          }) {
        HttpResponse<String> response = get(port, path);

        assertThat(response.statusCode()).as(path).isEqualTo(200);
        assertThat(response.body()).as(path).isEqualTo(UP);
      }
    }

    @Test
    void health_anonymous_showsNoComponentsOrDetails() throws Exception {
      HttpResponse<String> response = get(port, "/actuator/health");

      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.body()).isEqualTo("{" + GROUPS + "\"status\":\"UP\"}");
    }

    @Test
    void healthComponent_anonymous_isUnauthorized() throws Exception {
      assertThat(get(port, "/actuator/health/db").statusCode()).isEqualTo(401);
    }

    @Test
    void info_anonymous_revealsNoVersions() throws Exception {
      HttpResponse<String> response = get(port, "/actuator/info");

      assertThat(response.statusCode()).isEqualTo(200);
      assertThat(response.body()).isEqualTo("{}");
    }

    @Test
    void actuator_onlyHealthAndInfoExist() {
      assertThat(endpoints.getAllRootPaths()).containsExactlyInAnyOrder("health", "info");
    }

    @Test
    void readiness_refusingTraffic_takesTheAppOutOfRotationButKeepsItAlive() throws Exception {
      AvailabilityChangeEvent.publish(context, ReadinessState.REFUSING_TRAFFIC);
      try {
        HttpResponse<String> readiness = get(port, "/readyz");

        assertThat(readiness.statusCode()).isEqualTo(503);
        assertThat(readiness.body()).isEqualTo("{\"status\":\"OUT_OF_SERVICE\"}");
        assertThat(get(port, "/livez").statusCode()).isEqualTo(200);
      } finally {
        AvailabilityChangeEvent.publish(context, ReadinessState.ACCEPTING_TRAFFIC);
      }
    }
  }

  @Nested
  @SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
  @Import(PostgresContainerConfiguration.class)
  // JUnit runs @Nested tests only in non-static inner classes, so this cannot be static.
  // skipcq: JAVA-W1019
  class WithDatabaseDown {

    @LocalServerPort private int port;

    @Test
    void readiness_databaseDown_isUnavailableWithoutDetails() throws Exception {
      HttpResponse<String> readiness = get(port, "/readyz");
      HttpResponse<String> health = get(port, "/actuator/health");

      assertThat(readiness.statusCode()).isEqualTo(503);
      assertThat(readiness.body()).isEqualTo("{\"status\":\"DOWN\"}");
      assertThat(health.statusCode()).isEqualTo(503);
      assertThat(health.body()).isEqualTo("{" + GROUPS + "\"status\":\"DOWN\"}");
    }

    @Test
    void liveness_databaseDown_staysUpSoTheAppIsNotRestarted() throws Exception {
      HttpResponse<String> liveness = get(port, "/livez");

      assertThat(liveness.statusCode()).isEqualTo(200);
      assertThat(liveness.body()).isEqualTo(UP);
    }

    /**
     * Replaces the database health check with one that always fails and carries details a caller
     * must never see. Nested here so that only this context picks it up.
     */
    @TestConfiguration(proxyBeanMethods = false)
    static class DatabaseDown {

      @Bean
      HealthIndicator dbHealthContributor() {
        return () ->
            Health.down()
                .withDetail("database", "PostgreSQL 17.6")
                .withDetail("error", "x")
                .build();
      }
    }
  }

  private static HttpResponse<String> get(int port, String path)
      throws IOException, InterruptedException {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build();
    try (HttpClient client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
      return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
  }
}
