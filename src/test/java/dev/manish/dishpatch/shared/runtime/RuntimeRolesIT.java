package dev.manish.dishpatch.shared.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.github.kagkarlsson.scheduler.Scheduler;
import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.shared.jobs.ApiRoleConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * Each role does its own work and none of the other's (KAN-174). That one process does both by
 * default is what every other integration test runs on.
 */
class RuntimeRolesIT {

  private static final TaskDescriptor<Void> PROBE = TaskDescriptor.of("role-probe");

  @Nested
  @SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
  @ActiveProfiles("api")
  @Import({PostgresContainerConfiguration.class, ProbeTask.class})
  // JUnit runs @Nested tests only in non-static inner classes, so this cannot be static.
  // skipcq: JAVA-W1019
  class ApiRole {

    @LocalServerPort private int port;
    @Autowired private Scheduler scheduler;
    @Autowired private SchedulerClient client;
    @Autowired private MeterRegistry meters;

    @Test
    void api_servesRequests_andStoresTasksWithoutRunningThem() throws Exception {
      String instance = UUID.randomUUID().toString();
      client.scheduleIfNotExists(PROBE.instance(instance).scheduledTo(Instant.now()));

      assertThat(scheduler.getSchedulerState().isStarted()).isFalse();
      assertThat(client.getScheduledExecution(PROBE.instanceId(instance))).isPresent();
      assertThat(status(port, "/readyz")).isEqualTo(200);
      assertThat(status(port, "/actuator/health")).isEqualTo(200);
      assertThat(status(port, "/api/v1/orders")).isEqualTo(401);
      assertThat(meters.get("jvm.memory.used").meter().getId().getTag("role")).isEqualTo("api");
    }
  }

  @Nested
  // The port of the worker profile, not a random one, so the test sees what a worker listens on.
  @SpringBootTest(webEnvironment = WebEnvironment.DEFINED_PORT, properties = "WORKER_HEALTH_PORT=0")
  @ActiveProfiles("worker")
  @Import({PostgresContainerConfiguration.class, ProbeTask.class})
  // JUnit runs @Nested tests only in non-static inner classes, so this cannot be static.
  // skipcq: JAVA-W1019
  class WorkerRole {

    @LocalManagementPort private int healthPort;
    @Autowired private WebServerApplicationContext application;
    @Autowired private SchedulerClient client;
    @Autowired private Queue<String> runs;
    @Autowired private MeterRegistry meters;

    @Test
    void worker_runsTasks_andServesOnlyItsHealth() throws Exception {
      String instance = UUID.randomUUID().toString();
      client.scheduleIfNotExists(PROBE.instance(instance).scheduledTo(Instant.now()));
      await().until(() -> runs.contains(instance));

      assertThat(application.getWebServer().getPort()).isNegative();
      assertThat(status(healthPort, "/actuator/health/readiness")).isEqualTo(200);
      assertThat(status(healthPort, "/api/v1/orders")).isIn(401, 404);
      assertThat(meters.get("jvm.memory.used").meter().getId().getTag("role")).isEqualTo("worker");
    }
  }

  @Test
  void bothProfilesAtOnce_areRefused() {
    try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
      context.getEnvironment().setActiveProfiles("api", "worker");
      context.register(ApiRoleConfiguration.class);

      assertThatThrownBy(context::refresh)
          .rootCause()
          .hasMessageContaining("neither to run both roles");
    }
  }

  private static int status(int port, String path) throws Exception {
    try (HttpClient http = HttpClient.newHttpClient()) {
      return http.send(
              HttpRequest.newBuilder(URI.create("http://127.0.0.1:%d%s".formatted(port, path)))
                  .build(),
              HttpResponse.BodyHandlers.discarding())
          .statusCode();
    }
  }

  /** A task that records its runs. */
  @TestConfiguration(proxyBeanMethods = false)
  static class ProbeTask {

    @Bean
    Queue<String> probeRuns() {
      return new ConcurrentLinkedQueue<>();
    }

    @Bean
    OneTimeTask<Void> probeTask(Queue<String> probeRuns) {
      return Tasks.oneTime(PROBE).execute((instance, context) -> probeRuns.add(instance.getId()));
    }
  }
}
