package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.payment.PaymentAccountStopped.Reason;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.util.UUID;

/**
 * Tells one owner that a location can no longer take card payments (KAN-219). The task carries ids;
 * the owner's address and the location's name are read when it runs.
 *
 * @param locationId the location
 * @param ownerId the owner to tell
 * @param reason why card payments stopped
 * @param tenantId the restaurant
 * @param requestId the request or event that stopped them, for the logs
 */
public record PaymentAccountAlertTask(
    UUID locationId, UUID ownerId, Reason reason, UUID tenantId, String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<PaymentAccountAlertTask> TASK =
      TaskDescriptor.of("notification-payment-account-stopped", PaymentAccountAlertTask.class);

  static PaymentAccountAlertTask of(UUID locationId, UUID ownerId, Reason reason) {
    return new PaymentAccountAlertTask(
        locationId,
        ownerId,
        reason,
        TenantTaskData.currentTenantId(),
        RequestIdTaskData.currentRequestId());
  }
}
