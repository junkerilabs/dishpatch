package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import com.github.kagkarlsson.scheduler.task.TaskInstanceId;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Sends one order status update (KAN-106).
 *
 * @param orderId the order
 * @param status the status it moved to
 * @param tenantId its restaurant
 * @param requestId the request that changed it, for the logs
 * @param refundId the refund that a cancellation's email tells of too; {@code null} for none
 */
public record OrderStatusEmailTask(
    UUID orderId, OrderStatus status, UUID tenantId, String requestId, @Nullable UUID refundId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<OrderStatusEmailTask> TASK =
      TaskDescriptor.of("notification-order-status", OrderStatusEmailTask.class);

  static OrderStatusEmailTask of(UUID orderId, OrderStatus status) {
    return new OrderStatusEmailTask(
        orderId,
        status,
        TenantTaskData.currentTenantId(),
        RequestIdTaskData.currentRequestId(),
        null);
  }

  static OrderStatusEmailTask withRefund(UUID orderId, UUID refundId) {
    return new OrderStatusEmailTask(
        orderId,
        OrderStatus.CANCELLED,
        TenantTaskData.currentTenantId(),
        RequestIdTaskData.currentRequestId(),
        refundId);
  }

  /** The one task about an order's cancellation. */
  static TaskInstanceId cancellation(UUID orderId) {
    return TASK.instanceId("%s-%s".formatted(orderId, OrderStatus.CANCELLED));
  }
}
