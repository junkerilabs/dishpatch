package dev.manish.dishpatch.payment.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.util.UUID;

/**
 * Ends the card payment of one cancelled order (KAN-253): cancels its live PaymentIntents and gives
 * back a payment that already arrived.
 *
 * @param orderId the cancelled order
 * @param tenantId its restaurant
 * @param requestId the request that cancelled it, for the logs
 */
public record CancelledOrderTask(UUID orderId, UUID tenantId, String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<CancelledOrderTask> TASK =
      TaskDescriptor.of("payment-cancelled-order", CancelledOrderTask.class);

  static CancelledOrderTask of(UUID orderId) {
    return new CancelledOrderTask(
        orderId, TenantTaskData.currentTenantId(), RequestIdTaskData.currentRequestId());
  }
}
