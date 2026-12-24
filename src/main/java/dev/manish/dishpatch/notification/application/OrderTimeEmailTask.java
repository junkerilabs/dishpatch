package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.notification.domain.TimeEmail;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.time.Instant;
import java.util.UUID;

/**
 * Sends one email about the time of an order for later (KAN-301).
 *
 * @param orderId the order
 * @param email which email
 * @param requestedTime the time it is about; the email is dropped once the order has another time
 * @param tenantId its restaurant
 * @param requestId the request that set the time, for the logs
 */
public record OrderTimeEmailTask(
    UUID orderId, TimeEmail email, Instant requestedTime, UUID tenantId, String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<OrderTimeEmailTask> TASK =
      TaskDescriptor.of("notification-order-time", OrderTimeEmailTask.class);

  static OrderTimeEmailTask of(UUID orderId, TimeEmail email, Instant requestedTime) {
    return new OrderTimeEmailTask(
        orderId,
        email,
        requestedTime,
        TenantTaskData.currentTenantId(),
        RequestIdTaskData.currentRequestId());
  }
}
