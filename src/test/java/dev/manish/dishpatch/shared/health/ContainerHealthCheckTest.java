package dev.manish.dishpatch.shared.health;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

class ContainerHealthCheckTest {

  private HttpServer server;

  @AfterEach
  void stopServer() {
    if (server != null) {
      server.stop(0);
    }
  }

  @Test
  void check_endpointAnswers200_isHealthy() throws IOException {
    URI target = serve(200);

    assertThat(ContainerHealthCheck.check(target)).isEqualTo(ContainerHealthCheck.HEALTHY);
  }

  @Test
  void check_endpointAnswers503_isUnhealthy() throws IOException {
    URI target = serve(503);

    assertThat(ContainerHealthCheck.check(target)).isEqualTo(ContainerHealthCheck.UNHEALTHY);
  }

  @Test
  void check_nothingListening_isUnhealthy() throws IOException {
    int freePort;
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      freePort = socket.getLocalPort();
    }

    int result = ContainerHealthCheck.check(URI.create("http://127.0.0.1:" + freePort + "/readyz"));

    assertThat(result).isEqualTo(ContainerHealthCheck.UNHEALTHY);
  }

  @Test
  void run_endpointArgument_checksThatEndpoint() throws IOException {
    URI target = serve(200);

    int result = ContainerHealthCheck.run(new String[] {target.toString()});

    assertThat(result).isEqualTo(ContainerHealthCheck.HEALTHY);
  }

  @Test
  void run_noArgument_checksTheDefaultTarget() throws IOException {
    // Serves the default port itself; skipped where something else already holds it.
    try {
      server =
          HttpServer.create(
              new InetSocketAddress(
                  InetAddress.getLoopbackAddress(), ContainerHealthCheck.DEFAULT_TARGET.getPort()),
              0);
    } catch (BindException e) {
      Assumptions.abort("port 8080 is in use");
    }
    server.createContext(
        "/readyz",
        exchange -> {
          exchange.sendResponseHeaders(200, -1);
          exchange.close();
        });
    server.start();

    assertThat(ContainerHealthCheck.run(new String[0])).isEqualTo(ContainerHealthCheck.HEALTHY);
  }

  @Test
  void check_interrupted_isUnhealthyAndKeepsTheInterrupt() throws IOException {
    URI target = serve(200);

    Thread.currentThread().interrupt();
    int result = ContainerHealthCheck.check(target);
    boolean stillInterrupted = Thread.interrupted();

    assertThat(result).isEqualTo(ContainerHealthCheck.UNHEALTHY);
    assertThat(stillInterrupted).isTrue();
  }

  @Test
  void defaultTarget_isTheReadinessEndpointOnTheImagePort() {
    assertThat(ContainerHealthCheck.DEFAULT_TARGET).hasToString("http://127.0.0.1:8080/readyz");
  }

  private URI serve(int status) throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/readyz",
        exchange -> {
          exchange.sendResponseHeaders(status, -1);
          exchange.close();
        });
    server.start();
    return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/readyz");
  }
}
