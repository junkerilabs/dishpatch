package dev.manish.dishpatch.payment.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.util.UUID;

/**
 * The data of the task that processes one stored Stripe event in the worker.
 *
 * @param eventId the stored event
 * @param tenantId the event's tenant
 * @param requestId the webhook request that stored it, for its log lines
 */
public record StripeEventTask(UUID eventId, UUID tenantId, String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task that processes a stored Stripe event. */
  public static final TaskDescriptor<StripeEventTask> TASK =
      TaskDescriptor.of("payment-stripe-event", StripeEventTask.class);

  /**
   * Data for an event of the current tenant, from the current request.
   *
   * @param eventId the stored event
   * @return the data
   */
  static StripeEventTask of(UUID eventId) {
    return new StripeEventTask(
        eventId, TenantTaskData.currentTenantId(), RequestIdTaskData.currentRequestId());
  }
}
