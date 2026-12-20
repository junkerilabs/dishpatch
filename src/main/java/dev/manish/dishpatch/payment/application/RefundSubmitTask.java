package dev.manish.dishpatch.payment.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.util.UUID;

/**
 * Sends one pending refund to the payment provider (KAN-117).
 *
 * @param refundId the refund
 * @param tenantId its restaurant
 * @param requestId the request that asked for it, for the logs
 */
public record RefundSubmitTask(UUID refundId, UUID tenantId, String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<RefundSubmitTask> TASK =
      TaskDescriptor.of("payment-refund-submit", RefundSubmitTask.class);

  static RefundSubmitTask of(UUID refundId) {
    return new RefundSubmitTask(
        refundId, TenantTaskData.currentTenantId(), RequestIdTaskData.currentRequestId());
  }
}
