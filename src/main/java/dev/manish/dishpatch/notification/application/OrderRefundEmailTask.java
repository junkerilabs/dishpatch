package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.util.UUID;

/**
 * Tells a guest about one refund.
 *
 * @param orderId the order
 * @param refundId the refund
 * @param cancelled whether the email also says that the order is cancelled
 * @param tenantId its restaurant
 * @param requestId the request that gave the money back, for the logs
 */
public record OrderRefundEmailTask(
    UUID orderId, UUID refundId, boolean cancelled, UUID tenantId, String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<OrderRefundEmailTask> TASK =
      TaskDescriptor.of("notification-order-refund", OrderRefundEmailTask.class);

  static OrderRefundEmailTask of(UUID orderId, UUID refundId, boolean cancelled) {
    return new OrderRefundEmailTask(
        orderId,
        refundId,
        cancelled,
        TenantTaskData.currentTenantId(),
        RequestIdTaskData.currentRequestId());
  }
}
