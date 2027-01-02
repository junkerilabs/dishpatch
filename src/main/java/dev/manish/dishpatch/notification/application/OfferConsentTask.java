package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.util.UUID;

/**
 * Records that the guest of an order wants offers by email (KAN-514).
 *
 * @param orderId the order with the ticked box
 * @param tenantId its restaurant
 * @param requestId the request that caused it, for the logs
 */
public record OfferConsentTask(UUID orderId, UUID tenantId, String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<OfferConsentTask> TASK =
      TaskDescriptor.of("notification-offer-consent", OfferConsentTask.class);
}
