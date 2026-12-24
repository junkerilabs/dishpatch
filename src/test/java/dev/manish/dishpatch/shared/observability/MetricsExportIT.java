package dev.manish.dishpatch.shared.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sun.net.httpserver.HttpServer;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import io.micrometer.registry.otlp.OtlpMeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * With export switched on, the application really pushes its meters over OTLP to the configured
 * address, with the configured Authorization header (KAN-169). A stand-in collector on a free local
 * port records what arrives.
 */
@SpringBootTest(
    properties = {
      "DEPLOY_ENVIRONMENT=local",
      "OTLP_METRICS_ENABLED=true",
      "OTLP_METRICS_STEP=1s",
      "management.otlp.metrics.export.headers.Authorization=Basic test-credentials"
    })
@Import(PostgresContainerConfiguration.class)
class MetricsExportIT {

  private static final List<Push> PUSHES = new CopyOnWriteArrayList<>();
  private static final HttpServer COLLECTOR = startCollector();

  @Autowired private ApplicationContext context;

  @DynamicPropertySource
  static void collectorAddress(DynamicPropertyRegistry registry) {
    registry.add(
        "OTLP_METRICS_URL",
        () -> "http://localhost:%d/v1/metrics".formatted(COLLECTOR.getAddress().getPort()));
  }

  @AfterAll
  static void stopCollector() {
    COLLECTOR.stop(0);
  }

  @Test
  void enabledExport_pushesMetersToTheConfiguredAddressWithItsAuthorization() {
    assertThat(context.getBeanProvider(OtlpMeterRegistry.class).getIfAvailable()).isNotNull();

    await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> assertThat(PUSHES).isNotEmpty());

    Push push = PUSHES.getFirst();
    assertThat(push.contentType()).isEqualTo("application/x-protobuf");
    assertThat(push.authorization()).isEqualTo("Basic test-credentials");
    assertThat(push.bytes()).isPositive();
  }

  private static HttpServer startCollector() {
    try {
      HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
      server.createContext(
          "/v1/metrics",
          exchange -> {
            int bytes = exchange.getRequestBody().readAllBytes().length;
            PUSHES.add(
                new Push(
                    exchange.getRequestHeaders().getFirst("Content-Type"),
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    bytes));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
          });
      server.start();
      return server;
    } catch (IOException e) {
      throw new IllegalStateException("The stand-in collector could not start", e);
    }
  }

  private record Push(String contentType, String authorization, int bytes) {}
}
