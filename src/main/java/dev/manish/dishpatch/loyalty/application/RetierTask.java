package dev.manish.dishpatch.loyalty.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.time.Instant;
import java.util.UUID;

/**
 * The data of a tier refresh task: works out every member's tier again after the tiers or the tier
 * settings change (KAN-130). Each change schedules its own run, so a change made while a run is
 * under way is never missed; runs are safe to repeat.
 *
 * @param tenantId the tenant
 * @param requestId the request that changed the tiers, for the log lines
 */
public record RetierTask(UUID tenantId, String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The db-scheduler task that refreshes tiers. */
  public static final TaskDescriptor<RetierTask> TASK =
      TaskDescriptor.of("loyalty-retier", RetierTask.class);

  /**
   * Schedules a refresh of the current tenant's tiers, in the caller's transaction, so a change
   * that rolls back schedules nothing.
   *
   * @param scheduler db-scheduler's client
   * @param now when to run
   */
  static void schedule(SchedulerClient scheduler, Instant now) {
    RetierTask task =
        new RetierTask(TenantTaskData.currentTenantId(), RequestIdTaskData.currentRequestId());
    scheduler.scheduleIfNotExists(
        TASK.instance(UUID.randomUUID().toString()).data(task).scheduledTo(now));
  }
}
