package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.util.UUID;

/**
 * Sends one order status update (KAN-106).
 *
 * @param orderId the order
 * @param status the status it moved to
 * @param tenantId its restaurant
 * @param requestId the request that changed it, for the logs
 */
public record OrderStatusEmailTask(
    UUID orderId, OrderStatus status, UUID tenantId, String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<OrderStatusEmailTask> TASK =
      TaskDescriptor.of("notification-order-status", OrderStatusEmailTask.class);

  static OrderStatusEmailTask of(UUID orderId, OrderStatus status) {
    return new OrderStatusEmailTask(
        orderId, status, TenantTaskData.currentTenantId(), RequestIdTaskData.currentRequestId());
  }
}
