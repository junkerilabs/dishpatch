package dev.manish.dishpatch.payment.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.util.UUID;

/**
 * Deletes a person's customer, and so their saved cards, at Stripe after their data was erased here
 * (KAN-113). It carries Stripe's ids because the row that held them is gone by then.
 *
 * @param accountId Stripe's id for the connected account
 * @param customerId Stripe's id for the customer on it
 * @param tenantId the restaurant
 * @param requestId the request that erased the data, for the logs
 */
public record SavedCardRemovalTask(
    String accountId, String customerId, UUID tenantId, String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<SavedCardRemovalTask> TASK =
      TaskDescriptor.of("saved-card-removal", SavedCardRemovalTask.class);

  static SavedCardRemovalTask of(String accountId, String customerId) {
    return new SavedCardRemovalTask(
        accountId,
        customerId,
        TenantTaskData.currentTenantId(),
        RequestIdTaskData.currentRequestId());
  }
}
