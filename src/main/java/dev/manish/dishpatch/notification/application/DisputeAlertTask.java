package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.util.UUID;

/**
 * Tells one owner about a new dispute (KAN-234). The task carries ids; the owner's address and the
 * dispute are read when it runs.
 *
 * @param disputeId the dispute
 * @param ownerId the owner to tell
 * @param tenantId the restaurant
 * @param requestId the event that reported it, for the logs
 */
public record DisputeAlertTask(UUID disputeId, UUID ownerId, UUID tenantId, String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<DisputeAlertTask> TASK =
      TaskDescriptor.of("notification-dispute-opened", DisputeAlertTask.class);

  static DisputeAlertTask of(UUID disputeId, UUID ownerId) {
    return new DisputeAlertTask(
        disputeId, ownerId, TenantTaskData.currentTenantId(), RequestIdTaskData.currentRequestId());
  }
}
