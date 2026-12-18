package dev.manish.dishpatch.shared.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import jakarta.servlet.Filter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import({PostgresContainerConfiguration.class, VirtualThreadsIT.ThreadRecorder.class})
class VirtualThreadsIT {

  @LocalServerPort private int port;
  @Autowired private AtomicReference<Thread> requestThread;

  @Autowired
  @Qualifier("applicationTaskExecutor") private AsyncTaskExecutor taskExecutor;

  @Autowired private TaskScheduler taskScheduler;

  @Test
  void request_isHandledOnVirtualThread() throws Exception {
    HttpResponse<Void> response =
        HttpClient.newHttpClient()
            .send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/anything"))
                    .build(),
                HttpResponse.BodyHandlers.discarding());

    assertThat(response.statusCode()).isPositive();
    assertThat(requestThread.get()).isNotNull();
    assertThat(requestThread.get().isVirtual()).isTrue();
  }

  @Test
  void asyncTask_runsOnVirtualThread() throws Exception {
    boolean virtual =
        taskExecutor.submit(() -> Thread.currentThread().isVirtual()).get(5, TimeUnit.SECONDS);

    assertThat(virtual).isTrue();
  }

  @Test
  void scheduledTask_runsOnVirtualThread() throws Exception {
    CompletableFuture<Boolean> virtual = new CompletableFuture<>();

    taskScheduler.schedule(
        () -> virtual.complete(Thread.currentThread().isVirtual()), Instant.now());

    assertThat(virtual.get(5, TimeUnit.SECONDS)).isTrue();
  }

  /** Records the thread of the last request, and turns on scheduling as the worker role will. */
  @TestConfiguration(proxyBeanMethods = false)
  @EnableScheduling
  static class ThreadRecorder {

    @Bean
    AtomicReference<Thread> requestThread() {
      return new AtomicReference<>();
    }

    @Bean
    FilterRegistrationBean<Filter> threadRecordingFilter(AtomicReference<Thread> requestThread) {
      Filter filter =
          (request, response, chain) -> {
            requestThread.set(Thread.currentThread());
            chain.doFilter(request, response);
          };
      FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>(filter);
      registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
      return registration;
    }
  }
}
