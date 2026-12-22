package dev.manish.dishpatch.shared.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.DishpatchApplication;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.EnableAsync;

/**
 * Starts its own application rather than using the test framework's cached context, because the
 * test closes the application it runs against.
 */
class GracefulShutdownIT {

  @Test
  void shutdown_withRequestInFlight_letsTheRequestFinish() throws Exception {
    ConfigurableApplicationContext context =
        new SpringApplicationBuilder(
                DishpatchApplication.class, PostgresContainerConfiguration.class, SlowRequest.class)
            .properties("server.port=0")
            .run();
    try {
      SlowRequest slowRequest = context.getBean(SlowRequest.class);
      int port = ((WebServerApplicationContext) context).getWebServer().getPort();
      final CompletableFuture<HttpResponse<String>> response =
          HttpClient.newHttpClient()
              .sendAsync(
                  HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/slow"))
                      .timeout(Duration.ofSeconds(20))
                      .build(),
                  HttpResponse.BodyHandlers.ofString());
      assertThat(slowRequest.entered.await(10, TimeUnit.SECONDS)).isTrue();

      final Thread closing = Thread.ofPlatform().start(context::close);
      try {
        assertThat(refusesNewConnections(port, Duration.ofSeconds(10))).isTrue();
      } finally {
        // Released even when the assertion fails, so the request and the close end promptly.
        slowRequest.release.countDown();
      }

      HttpResponse<String> completed = response.get(20, TimeUnit.SECONDS);
      assertThat(completed.statusCode()).isEqualTo(200);
      assertThat(completed.body()).isEqualTo(SlowRequest.FINISHED);
      assertThat(slowRequest.finished).isTrue();
      closing.join(Duration.ofSeconds(30));
      assertThat(closing.isAlive()).isFalse();
      assertThat(context.isActive()).isFalse();
    } finally {
      // Already closed when the test passes; stops the application if an assertion failed first.
      context.close();
    }
  }

  @Test
  void shutdown_withAsyncTaskRunning_waitsForTheTask() throws Exception {
    ConfigurableApplicationContext context =
        new SpringApplicationBuilder(
                DishpatchApplication.class,
                PostgresContainerConfiguration.class,
                SlowTaskConfiguration.class)
            .properties("server.port=0")
            .run();
    TaskProbe task = context.getBean(TaskProbe.class);
    Thread closing = null;
    try {
      context.getBean(SlowTask.class).run();
      assertThat(task.entered.await(10, TimeUnit.SECONDS)).isTrue();
      assertThat(task.ranOnVirtualThread).isTrue();

      closing = Thread.ofPlatform().start(context::close);
      closing.join(Duration.ofSeconds(1));
      // Close is still waiting for the running task rather than abandoning it.
      assertThat(closing.isAlive()).isTrue();
      assertThat(task.finished).isFalse();
    } finally {
      task.release.countDown();
      if (closing != null) {
        closing.join(Duration.ofSeconds(30));
      }
      context.close();
    }
    assertThat(task.finished).isTrue();
    assertThat(closing.isAlive()).isFalse();
  }

  /**
   * Waits until the server stops accepting connections, which is the first step of shutdown.
   *
   * @return true once a connection is refused, false if the server still accepted them at the end
   */
  private static boolean refusesNewConnections(int port, Duration within) {
    Instant deadline = Instant.now().plus(within);
    while (Instant.now().isBefore(deadline)) {
      try (Socket ignored = new Socket(InetAddress.getLoopbackAddress(), port)) {
        Thread.onSpinWait();
      } catch (IOException refused) {
        return true;
      }
    }
    return false;
  }

  /** Latches shared by the test and the task; kept apart because the task bean is a proxy. */
  static final class TaskProbe {
    final CountDownLatch entered = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
    final AtomicBoolean finished = new AtomicBoolean();
    final AtomicBoolean ranOnVirtualThread = new AtomicBoolean();
  }

  /** Registers an {@code @Async} task that runs until the test releases it. */
  @TestConfiguration(proxyBeanMethods = false)
  @EnableAsync
  static class SlowTaskConfiguration {

    @Bean
    TaskProbe taskProbe() {
      return new TaskProbe();
    }

    @Bean
    SlowTask slowTask(TaskProbe probe) {
      return new SlowTask(probe);
    }
  }

  /** Waits on the probe's release latch inside an {@code @Async} method. */
  static class SlowTask {

    private final TaskProbe probe;

    SlowTask(TaskProbe probe) {
      this.probe = probe;
    }

    @Async
    public void run() throws InterruptedException {
      probe.ranOnVirtualThread.set(Thread.currentThread().isVirtual());
      probe.entered.countDown();
      if (probe.release.await(20, TimeUnit.SECONDS)) {
        probe.finished.set(true);
      }
    }
  }

  /** Holds requests to /slow until the test releases them. */
  @TestConfiguration(proxyBeanMethods = false)
  static class SlowRequest {

    static final String FINISHED = "finished";

    final CountDownLatch entered = new CountDownLatch(1);
    final CountDownLatch release = new CountDownLatch(1);
    final AtomicBoolean finished = new AtomicBoolean();

    @Bean
    FilterRegistrationBean<Filter> slowRequestFilter() {
      Filter filter =
          (request, response, chain) -> {
            if (!"/slow".equals(((HttpServletRequest) request).getRequestURI())) {
              chain.doFilter(request, response);
              return;
            }
            entered.countDown();
            try {
              if (!release.await(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("the test never released the request");
              }
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              throw new IllegalStateException(e);
            }
            // Answers directly: an error status would go through Tomcat's error dispatch, which is
            // not what this test is about. The whole response goes out before the filter returns.
            // Spring Boot counts a request as finished once the servlet returns, and Tomcat writes
            // what is still buffered only after that, so a buffered answer could race the server
            // closing its connections.
            byte[] body = FINISHED.getBytes(StandardCharsets.UTF_8);
            response.setContentType("text/plain");
            response.setContentLength(body.length);
            response.getOutputStream().write(body);
            response.flushBuffer();
            finished.set(true);
          };
      FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(filter);
      registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
      return registration;
    }
  }
}
