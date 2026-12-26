package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.location.FeeWaiverNotice;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.time.Instant;
import java.util.UUID;

/**
 * Tells one owner that a location's monthly plan stops turning the service fee off (KAN-233). The
 * task carries ids; the owner's address is read when it runs.
 *
 * @param locationId the location on the plan
 * @param reason what happened to the plan
 * @param endsAt when the fee comes back, or came back
 * @param ownerId the owner to tell
 * @param tenantId the restaurant
 * @param requestId the request that changed the plan, for the logs
 */
public record FeeWaiverAlertTask(
    UUID locationId,
    FeeWaiverNotice.Reason reason,
    Instant endsAt,
    UUID ownerId,
    UUID tenantId,
    String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<FeeWaiverAlertTask> TASK =
      TaskDescriptor.of("notification-fee-waiver", FeeWaiverAlertTask.class);

  static FeeWaiverAlertTask of(FeeWaiverNotice notice, UUID ownerId) {
    return new FeeWaiverAlertTask(
        notice.locationId(),
        notice.reason(),
        notice.endsAt(),
        ownerId,
        TenantTaskData.currentTenantId(),
        RequestIdTaskData.currentRequestId());
  }

  String instanceId() {
    return "%s:%s:%d:%s".formatted(locationId, reason, endsAt.toEpochMilli(), ownerId);
  }
}
