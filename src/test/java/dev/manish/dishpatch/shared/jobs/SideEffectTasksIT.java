package dev.manish.dishpatch.shared.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import com.github.kagkarlsson.scheduler.task.TaskInstanceId;
import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.shared.logging.LogFields;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Proves side-effect tasks on PostgreSQL: they are scheduled in the business transaction, retried
 * and then kept when they keep failing, can be run again by hand, and carry the request id.
 */
@SpringBootTest(properties = "db-scheduler.polling-interval=200ms")
@Import({PostgresContainerConfiguration.class, SideEffectTasksIT.TestTasks.class})
@ExtendWith(OutputCaptureExtension.class)
class SideEffectTasksIT {

  private static final TaskDescriptor<Effect> EFFECT =
      TaskDescriptor.of("test-effect", Effect.class);

  @Autowired private SchedulerClient schedulerClient;
  @Autowired private TransactionTemplate transactionTemplate;
  @Autowired private JdbcClient jdbc;
  @Autowired private Outcomes outcomes;

  @Test
  void task_scheduledInRolledBackTransaction_isNotStored() {
    transactionTemplate.executeWithoutResult(status -> {
      schedule("rolled-back", Instant.now().plus(Duration.ofHours(1)));
      status.setRollbackOnly();
    });

    assertThat(row("rolled-back")).isEmpty();
  }

  @Test
  void task_scheduledInCommittedTransaction_runsWithRequestIdOfScheduler(CapturedOutput output)
      throws Exception {
    MDC.put(LogFields.REQUEST_ID, "req-123");
    try {
      transactionTemplate.executeWithoutResult(status -> schedule("committed", Instant.now()));
    } finally {
      MDC.remove(LogFields.REQUEST_ID);
    }

    await(() -> outcomes.requestIds.containsKey("committed"));
    assertThat(outcomes.requestIds).containsEntry("committed", "req-123");
    await(() -> row("committed").isEmpty());
    await(() -> output.toString().contains("\"taskInstance\":\"committed\""));
    assertThat(
            output
                .toString()
                .lines()
                .filter(line -> line.contains("\"taskInstance\":\"committed\"")))
        .anyMatch(line -> line.contains("\"requestId\":\"req-123\""));
  }

  @Test
  void failedTask_isRetriedWithBackoff() throws Exception {
    outcomes.failing.put("retried", true);
    Instant before = Instant.now();

    schedule("retried", Instant.now());

    await(() -> row("retried").map(r -> r.consecutiveFailures() == 1).orElse(false));
    Row row = row("retried").orElseThrow();
    assertThat(row.executionTime())
        .isAfter(before.plus(SideEffectRetries.FIRST_RETRY_DELAY).minusSeconds(1))
        .isBefore(before.plus(SideEffectRetries.FIRST_RETRY_DELAY).plusSeconds(10));
  }

  @Test
  void taskOutOfRetries_isKeptAsFailed_andCanBeRunAgain(CapturedOutput output) throws Exception {
    outcomes.failing.put("kept", true);
    schedule("kept", Instant.now().plus(Duration.ofHours(1)));
    jdbc.sql(
            "UPDATE scheduled_tasks SET consecutive_failures = :failures, execution_time = now()"
                + " WHERE task_name = 'test-effect' AND task_instance = 'kept'")
        .param("failures", SideEffectRetries.MAX_RETRIES)
        .update();

    await(() ->
        row("kept").map(r -> r.executionTime().equals(SideEffectRetries.KEPT_UNTIL)).orElse(false));
    assertThat(row("kept").orElseThrow().consecutiveFailures())
        .isEqualTo(SideEffectRetries.MAX_RETRIES + 1);
    await(() -> output.toString().contains("kept for a manual retry"));

    outcomes.failing.put("kept", false);
    schedulerClient.reschedule(TaskInstanceId.of(EFFECT.getTaskName(), "kept"), Instant.now());

    await(() -> row("kept").isEmpty());
  }

  private void schedule(String id, Instant when) {
    schedulerClient.scheduleIfNotExists(
        EFFECT
            .instance(id)
            .data(new Effect(RequestIdTaskData.currentRequestId()))
            .scheduledTo(when));
  }

  private java.util.Optional<Row> row(String id) {
    return jdbc.sql(
            "SELECT execution_time, consecutive_failures FROM scheduled_tasks"
                + " WHERE task_name = 'test-effect' AND task_instance = :id")
        .param("id", id)
        .query((rs, n) ->
            new Row(
                rs.getObject("execution_time", java.time.OffsetDateTime.class).toInstant(),
                rs.getInt("consecutive_failures")))
        .optional();
  }

  private static void await(BooleanSupplier condition) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > deadline) {
        throw new AssertionError("Condition not met within 15s");
      }
      Thread.sleep(50);
    }
  }

  record Effect(String requestId) implements RequestIdTaskData {}

  record Row(Instant executionTime, int consecutiveFailures) {}

  /** What the test task saw, and which instances it should fail. */
  static final class Outcomes {
    final Map<String, String> requestIds = new ConcurrentHashMap<>();
    final Map<String, Boolean> failing = new ConcurrentHashMap<>();
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class TestTasks {

    @Bean
    Outcomes outcomes() {
      return new Outcomes();
    }

    @Bean
    OneTimeTask<Effect> effectTask(Outcomes outcomes) {
      return Tasks.oneTime(EFFECT)
          .onFailure(SideEffectRetries.retryThenKeep())
          .execute((instance, context) -> {
            String id = instance.getId();
            String requestId = MDC.get(LogFields.REQUEST_ID);
            outcomes.requestIds.put(id, requestId == null ? "" : requestId);
            if (outcomes.failing.getOrDefault(id, false)) {
              throw new IllegalStateException("Simulated failure for " + id);
            }
          });
    }
  }
}
