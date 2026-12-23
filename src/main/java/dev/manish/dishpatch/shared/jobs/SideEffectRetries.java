package dev.manish.dishpatch.shared.jobs;

import com.github.kagkarlsson.scheduler.task.ExecutionComplete;
import com.github.kagkarlsson.scheduler.task.FailureHandler;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The retry policy for side-effect tasks: emails, print jobs, refunds and other calls that run
 * after the business change commits (ADR 0013).
 *
 * <p>A failed run is retried with exponential backoff, {@value #MAX_RETRIES} times over about two
 * hours. After the last retry the task is not deleted: it is kept with its failure count and moved
 * to {@link #KEPT_UNTIL}, far in the future, where it waits for someone to run it again with {@code
 * SchedulerClient.reschedule} (docs/operations/jobs.md). Its last error is logged at {@code ERROR}.
 *
 * <pre>{@code
 * Tasks.oneTime(TASK).onFailure(SideEffectRetries.retryThenKeep()).execute(...)
 * }</pre>
 */
public final class SideEffectRetries {

  /** Retries after the first failure. */
  public static final int MAX_RETRIES = 8;

  /** Delay before the first retry; each next one waits twice as long. */
  public static final Duration FIRST_RETRY_DELAY = Duration.ofSeconds(30);

  /** Where a task that ran out of retries waits until it is run again by hand. */
  public static final Instant KEPT_UNTIL = Instant.parse("9999-01-01T00:00:00Z");

  private static final Logger LOG = LoggerFactory.getLogger(SideEffectRetries.class);

  /** Constants and factory only. */
  private SideEffectRetries() {}

  /**
   * Retries with backoff, then keeps the task as failed.
   *
   * @param <T> the task's data type
   * @return the failure handler to pass to the task builder's {@code onFailure}
   */
  public static <T> FailureHandler<T> retryThenKeep() {
    return retryThenKeep(complete -> {});
  }

  /**
   * Retries with backoff, then keeps the task as failed and tells the caller it gave up, for
   * example to count it.
   *
   * @param <T> the task's data type
   * @param gaveUp runs, in the task's request and tenant context, once the task is kept
   * @return the failure handler to pass to the task builder's {@code onFailure}
   */
  public static <T> FailureHandler<T> retryThenKeep(Consumer<ExecutionComplete> gaveUp) {
    return FailureHandler.<T>maxRetries(MAX_RETRIES)
        .withBackoff(FIRST_RETRY_DELAY, 2.0)
        .then(
            (complete, operations) -> operations.reschedule(complete, KEPT_UNTIL),
            complete -> {
              logGaveUp(complete);
              TaskContextInterceptor.withContextOf(
                  complete.getExecution().taskInstance, () -> gaveUp.accept(complete));
            });
  }

  /**
   * Logs, with the task's request id and tenant, that a task ran out of retries and is kept.
   *
   * @param complete the last failed run
   */
  private static void logGaveUp(ExecutionComplete complete) {
    var instance = complete.getExecution().taskInstance;
    TaskContextInterceptor.withContextOf(
        instance,
        () ->
            LOG.atError()
                .setMessage("Task failed after all retries and is kept for a manual retry")
                .addKeyValue("task", instance.getTaskName())
                .addKeyValue("taskInstance", instance.getId())
                .addKeyValue("attempts", complete.getExecution().consecutiveFailures + 1)
                .setCause(complete.getCause().orElse(null))
                .log());
  }
}
