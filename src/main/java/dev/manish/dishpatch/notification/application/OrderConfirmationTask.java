package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.util.UUID;

/**
 * Sends one order's confirmation email (KAN-105). The data holds ids only; the address is read when
 * the task runs.
 *
 * @param orderId the order
 * @param tenantId its restaurant
 * @param requestId the request that placed it, for the logs
 */
public record OrderConfirmationTask(UUID orderId, UUID tenantId, String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<OrderConfirmationTask> TASK =
      TaskDescriptor.of("notification-order-confirmation", OrderConfirmationTask.class);

  /**
   * The same email when staff send it again. A task of its own, so it never stands behind one that
   * the location's setting holds back.
   */
  public static final TaskDescriptor<OrderConfirmationTask> RECEIPT =
      TaskDescriptor.of("notification-order-receipt", OrderConfirmationTask.class);

  static OrderConfirmationTask of(UUID orderId) {
    return new OrderConfirmationTask(
        orderId, TenantTaskData.currentTenantId(), RequestIdTaskData.currentRequestId());
  }
}
