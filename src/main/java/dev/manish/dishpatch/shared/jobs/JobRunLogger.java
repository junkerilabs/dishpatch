package dev.manish.dishpatch.shared.jobs;

import com.github.kagkarlsson.scheduler.event.AbstractSchedulerListener;
import com.github.kagkarlsson.scheduler.task.ExecutionComplete;
import com.github.kagkarlsson.scheduler.task.TaskInstance;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Records each task run as one structured log line: task, instance, outcome and duration.
 *
 * <p>db-scheduler keeps only the latest success and failure per task in its table, and its metrics
 * are aggregates, so this line is the per-run record. A failure's exception is logged separately by
 * db-scheduler's failure logger. A job that processes items logs its own count with the same task
 * name.
 */
public final class JobRunLogger extends AbstractSchedulerListener {

  private static final Logger LOG = LoggerFactory.getLogger(JobRunLogger.class);

  @Override
  public void onExecutionComplete(ExecutionComplete executionComplete) {
    var instance = executionComplete.getExecution().taskInstance;
    RequestIdExecutionInterceptor.withRequestIdOf(instance, () -> log(instance, executionComplete));
  }

  /**
   * Writes the per-run line.
   *
   * @param instance the task that ran
   * @param executionComplete the run's outcome and duration
   */
  private static void log(TaskInstance<?> instance, ExecutionComplete executionComplete) {
    LOG.atInfo()
        .setMessage("Job run finished")
        .addKeyValue("task", instance.getTaskName())
        .addKeyValue("taskInstance", instance.getId())
        .addKeyValue("outcome", executionComplete.getResult())
        .addKeyValue("durationMs", executionComplete.getDuration().toMillis())
        .log();
  }
}
