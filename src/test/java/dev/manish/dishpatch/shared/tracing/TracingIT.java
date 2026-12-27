package dev.manish.dishpatch.shared.tracing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.exporter.FinishedSpan;
import io.micrometer.tracing.exporter.SpanReporter;
import io.micrometer.tracing.otel.bridge.OtelFinishedSpan;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Traces as they would leave the application (KAN-187): a request's trace goes on in the tasks it
 * schedules, and no span holds an address, a token or the text of an exception.
 */
@SpringBootTest(
    properties = {"TRACING_SAMPLING_PROBABILITY=1", "db-scheduler.polling-interval=200ms"})
@AutoConfigureMockMvc
@Import({PostgresContainerConfiguration.class, TracingIT.TestTasks.class})
class TracingIT {

  private static final TaskDescriptor<Effect> EFFECT =
      TaskDescriptor.of("test-traced", Effect.class);

  @Autowired private MockMvc mvc;
  @Autowired private DataSource dataSource;
  @Autowired private SchedulerClient schedulerClient;
  @Autowired private ObservationRegistry observations;
  @Autowired private MeterRegistry meters;
  @Autowired private ApplicationContext context;
  @Autowired private Spans spans;

  @Test
  void taskScheduledInTrace_runsInThatTrace_underTheSpanThatScheduledIt() {
    String id = UUID.randomUUID().toString();
    String caller = "caller-" + id;

    Observation.createNotStarted(caller, observations)
        .observe(() -> {
          schedulerClient.scheduleIfNotExists(
              EFFECT
                  .instance(id)
                  .data(new Effect(RequestIdTaskData.currentRequestId(), ""))
                  .scheduledTo(Instant.now()));
        });

    FinishedSpan scheduling = spans.waitFor(caller);
    FinishedSpan run = spans.waitForChildOf(scheduling);
    assertThat(run.getName()).isEqualTo("task test-traced");
    assertThat(run.getTraceId()).isEqualTo(scheduling.getTraceId());
    assertThat(meters.find("dishpatch.tasks").meters()).isEmpty();
  }

  @Test
  void failedTask_isMarkedFailed_withoutTheTextOfItsException() {
    String email = TestData.email();
    String caller = "caller-" + UUID.randomUUID();
    Observation.createNotStarted(caller, observations)
        .observe(() -> {
          schedulerClient.scheduleIfNotExists(
              EFFECT
                  .instance(UUID.randomUUID().toString())
                  .data(new Effect(RequestIdTaskData.currentRequestId(), email))
                  .scheduledTo(Instant.now()));
        });

    SpanData run = OtelFinishedSpan.toOtel(spans.waitForChildOf(spans.waitFor(caller)));

    assertThat(run.getStatus().getStatusCode().name()).isEqualTo("ERROR");
    assertThat(run.getStatus().getDescription()).isEmpty();
    assertThat(run.getEvents())
        .singleElement()
        .satisfies(event ->
            assertThat(event.getAttributes().asMap().values())
                .containsExactly(IllegalStateException.class.getName()));
    assertThat(run.toString()).doesNotContain(email);
  }

  @Test
  void request_isNamedByItsRoute_andItsAddressIsLeftOut() throws Exception {
    String slug = "t-" + UUID.randomUUID();
    JdbcClient.create(dataSource)
        .sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(UUID.randomUUID(), slug, slug)
        .update();
    String token = TestData.secret("", 40);
    mvc.perform(get("/api/v1/orders/lookup/{token}", token).header("X-Tenant", slug));

    FinishedSpan request = spans.waitFor("http get /api/v1/orders/lookup/{token}");

    assertThat(request.getTags())
        .containsEntry("uri", "/api/v1/orders/lookup/{token}")
        .doesNotContainKey("http.url");
    assertThat(spans.all)
        .noneMatch(span -> span.toString().contains(token))
        .noneMatch(span -> span.getName().startsWith("security"));
  }

  @Test
  void withoutAnExporterAddress_nothingIsSent() {
    assertThat(context.getBeanProvider(OtlpHttpSpanExporter.class).getIfAvailable()).isNull();
  }

  record Effect(String requestId, String failure) implements RequestIdTaskData {}

  /** Collects what an exporter would send, after the privacy filter. */
  static final class Spans {
    final List<FinishedSpan> all = new CopyOnWriteArrayList<>();

    FinishedSpan waitFor(String name) {
      return waitUntilFound(() -> all.stream().filter(span -> name.equals(span.getName())));
    }

    FinishedSpan waitForChildOf(FinishedSpan parent) {
      return waitUntilFound(
          () -> all.stream().filter(span -> parent.getSpanId().equals(span.getParentId())));
    }

    private static FinishedSpan waitUntilFound(Supplier<Stream<FinishedSpan>> search) {
      return await()
          .atMost(Duration.ofSeconds(20))
          .until(() -> search.get().findFirst(), Optional::isPresent)
          .orElseThrow();
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class TestTasks {

    @Bean
    Spans spans() {
      return new Spans();
    }

    @Bean
    SpanReporter spanReporter(Spans spans) {
      return spans.all::add;
    }

    @Bean
    OneTimeTask<Effect> tracedTask() {
      return Tasks.oneTime(EFFECT)
          .onFailure(SideEffectRetries.retryThenKeep())
          .execute((instance, context) -> {
            if (!instance.getData().failure().isEmpty()) {
              throw new IllegalStateException(instance.getData().failure());
            }
          });
    }
  }
}
