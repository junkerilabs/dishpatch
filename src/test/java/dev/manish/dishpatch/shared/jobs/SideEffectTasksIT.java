package dev.manish.dishpatch.shared.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import com.github.kagkarlsson.scheduler.task.TaskInstanceId;
import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.shared.logging.LogFields;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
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
  void task_scheduledInCommittedTransaction_runsWithRequestIdOfScheduler(CapturedOutput output) {
    MDC.put(LogFields.REQUEST_ID, "req-123");
    try {
      transactionTemplate.executeWithoutResult(status -> schedule("committed", Instant.now()));
    } finally {
      MDC.remove(LogFields.REQUEST_ID);
    }

    await()
        .atMost(Duration.ofSeconds(15))
        .until(() -> outcomes.requestIds.containsKey("committed"));
    assertThat(outcomes.requestIds).containsEntry("committed", "req-123");
    await().atMost(Duration.ofSeconds(15)).until(() -> row("committed").isEmpty());
    await()
        .atMost(Duration.ofSeconds(15))
        .until(() -> output.toString().contains("\"taskInstance\":\"committed\""));
    assertThat(
            output
                .toString()
                .lines()
                .filter(line -> line.contains("\"taskInstance\":\"committed\"")))
        .anyMatch(line -> line.contains("\"requestId\":\"req-123\""));
  }

  @Test
  void failedTask_isRetriedWithBackoff() {
    outcomes.failing.put("retried", true);

    schedule("retried", Instant.now());

    await()
        .atMost(Duration.ofSeconds(15))
        .until(() -> row("retried").map(r -> r.consecutiveFailures() == 1).orElse(false));
    Row row = row("retried").orElseThrow();
    assertThat(Duration.between(row.lastFailure(), row.executionTime()))
        .isBetween(
            SideEffectRetries.FIRST_RETRY_DELAY.minusSeconds(1),
            SideEffectRetries.FIRST_RETRY_DELAY.plusSeconds(1));
  }

  @Test
  void taskOutOfRetries_isKeptAsFailed_andCanBeRunAgain(CapturedOutput output) {
    outcomes.failing.put("kept", true);
    schedule("kept", Instant.now().plus(Duration.ofHours(1)));
    jdbc.sql(
            "UPDATE scheduled_tasks SET consecutive_failures = :failures, execution_time = now()"
                + " WHERE task_name = 'test-effect' AND task_instance = 'kept'")
        .param("failures", SideEffectRetries.MAX_RETRIES)
        .update();

    await()
        .atMost(Duration.ofSeconds(15))
        .until(() ->
            row("kept")
                .map(r -> r.executionTime().equals(SideEffectRetries.KEPT_UNTIL))
                .orElse(false));
    assertThat(row("kept").orElseThrow().consecutiveFailures())
        .isEqualTo(SideEffectRetries.MAX_RETRIES + 1);
    await()
        .atMost(Duration.ofSeconds(15))
        .until(() -> output.toString().contains("kept for a manual retry"));

    outcomes.failing.put("kept", false);
    schedulerClient.reschedule(TaskInstanceId.of(EFFECT.getTaskName(), "kept"), Instant.now());

    await().atMost(Duration.ofSeconds(15)).until(() -> row("kept").isEmpty());
  }

  private void schedule(String id, Instant when) {
    schedulerClient.scheduleIfNotExists(
        EFFECT
            .instance(id)
            .data(new Effect(RequestIdTaskData.currentRequestId()))
            .scheduledTo(when));
  }

  private Optional<Row> row(String id) {
    return jdbc.sql(
            "SELECT execution_time, consecutive_failures, last_failure FROM scheduled_tasks"
                + " WHERE task_name = 'test-effect' AND task_instance = :id")
        .param("id", id)
        .query((rs, n) ->
            new Row(
                rs.getObject("execution_time", OffsetDateTime.class).toInstant(),
                rs.getInt("consecutive_failures"),
                Optional.ofNullable(rs.getObject("last_failure", OffsetDateTime.class))
                    .map(OffsetDateTime::toInstant)
                    .orElse(Instant.EPOCH)))
        .optional();
  }

  record Effect(String requestId) implements RequestIdTaskData {}

  record Row(Instant executionTime, int consecutiveFailures, Instant lastFailure) {}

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
