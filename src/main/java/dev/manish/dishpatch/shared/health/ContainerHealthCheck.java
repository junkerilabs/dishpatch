package dev.manish.dishpatch.shared.health;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Asks the running application whether it is ready, for the container runtime's health check.
 *
 * <p>The production image has no shell or HTTP client, so the container's health check starts a
 * small JVM with this class instead. It uses only the JDK, so it runs from the application's
 * classes directory without Spring on the class path. The process exits with 0 when the endpoint
 * answers 200 and with 1 for any other status, a timeout or a refused connection.
 */
public final class ContainerHealthCheck {

  /** The readiness endpoint on the port the image exposes. */
  static final URI DEFAULT_TARGET = URI.create("http://127.0.0.1:8080/readyz");

  /** Exit status the container runtime reads as healthy. */
  static final int HEALTHY = 0;

  /** Exit status the container runtime reads as unhealthy. */
  static final int UNHEALTHY = 1;

  private static final Duration TIMEOUT = Duration.ofSeconds(3);

  /** Not instantiated; the class only holds the entry point and its helpers. */
  private ContainerHealthCheck() {}

  /**
   * Checks the endpoint and exits with the result.
   *
   * @param args an optional endpoint to check instead of {@link #DEFAULT_TARGET}
   */
  public static void main(String[] args) {
    // Ending the JVM cannot run inside the test JVM; run(String[]) carries the tested logic.
    System.exit(run(args)); // skipcq: TCV-001
  }

  /**
   * Picks the endpoint from the arguments and checks it, so the exit status can be tested without
   * ending the JVM.
   *
   * @param args an optional endpoint to check instead of {@link #DEFAULT_TARGET}
   * @return the exit status for the container runtime
   */
  static int run(String[] args) {
    URI target = args.length > 0 ? URI.create(args[0]) : DEFAULT_TARGET;
    return check(target);
  }

  /**
   * Calls the endpoint once.
   *
   * @param target the health endpoint to call
   * @return {@link #HEALTHY} for a 200 answer, otherwise {@link #UNHEALTHY}
   */
  static int check(URI target) {
    HttpRequest request = HttpRequest.newBuilder(target).timeout(TIMEOUT).GET().build();
    try (HttpClient client =
        HttpClient.newBuilder()
            .connectTimeout(TIMEOUT)
            .proxy(HttpClient.Builder.NO_PROXY)
            .build()) {
      HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
      return response.statusCode() == 200 ? HEALTHY : UNHEALTHY;
    } catch (IOException e) {
      return UNHEALTHY;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return UNHEALTHY;
    }
  }
}
