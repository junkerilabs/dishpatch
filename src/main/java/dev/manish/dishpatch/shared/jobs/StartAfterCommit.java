package dev.manish.dishpatch.shared.jobs;

import com.github.kagkarlsson.scheduler.Scheduler;
import com.github.kagkarlsson.scheduler.event.AbstractSchedulerListener;
import com.github.kagkarlsson.scheduler.task.TaskInstanceId;
import java.time.Clock;
import java.time.Instant;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Starts a task that is due now as soon as the transaction that scheduled it commits.
 *
 * <p>db-scheduler looks for due tasks the moment one is scheduled ({@code
 * immediate-execution-enabled}). Side-effect tasks are scheduled inside the business transaction,
 * so that look comes before the commit, finds nothing, and the task would wait for the next poll.
 * This looks once more after the commit. It only wakes the scheduler: which instance runs the task,
 * and that it runs once, is still decided by the row it claims. A rolled-back transaction wakes
 * nothing.
 */
class StartAfterCommit extends AbstractSchedulerListener {

  private final ObjectProvider<Scheduler> scheduler;
  private final Clock clock;

  /**
   * Creates the listener.
   *
   * @param scheduler the scheduler to wake, looked up late because it is built with its listeners
   * @param clock tells whether a task is due
   */
  StartAfterCommit(ObjectProvider<Scheduler> scheduler, Clock clock) {
    this.scheduler = scheduler;
    this.clock = clock;
  }

  @Override
  public void onExecutionScheduled(TaskInstanceId taskInstanceId, Instant executionTime) {
    if (!TransactionSynchronizationManager.isSynchronizationActive()
        || executionTime.isAfter(clock.instant())) {
      return;
    }
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            scheduler.ifAvailable(Scheduler::triggerCheckForDueExecutions);
          }
        });
  }
}
