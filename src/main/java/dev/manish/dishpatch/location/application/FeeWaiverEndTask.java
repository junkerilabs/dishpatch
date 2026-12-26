package dev.manish.dishpatch.location.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.time.Instant;
import java.util.UUID;

/**
 * Ends a location's fee waiver when its paid period is over (KAN-233). A renewal schedules another
 * task for the new end, and this one then finds nothing to do.
 *
 * @param locationId the location
 * @param paidThrough the end of the period
 * @param tenantId the restaurant
 * @param requestId the request that set the period, for the logs
 */
public record FeeWaiverEndTask(UUID locationId, Instant paidThrough, UUID tenantId, String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<FeeWaiverEndTask> TASK =
      TaskDescriptor.of("location-fee-waiver-end", FeeWaiverEndTask.class);

  /**
   * Schedules the end of a period, in the caller's transaction. Scheduling the same end again does
   * nothing.
   *
   * @param scheduler db-scheduler's client
   * @param locationId the location in the current tenant
   * @param paidThrough the end of the period
   */
  static void schedule(SchedulerClient scheduler, UUID locationId, Instant paidThrough) {
    scheduler.scheduleIfNotExists(
        TASK.instance("%s:%d".formatted(locationId, paidThrough.toEpochMilli()))
            .data(
                new FeeWaiverEndTask(
                    locationId,
                    paidThrough,
                    TenantTaskData.currentTenantId(),
                    RequestIdTaskData.currentRequestId()))
            .scheduledTo(paidThrough));
  }
}
