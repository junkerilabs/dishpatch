package dev.manish.dishpatch.delivery.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.util.UUID;

/**
 * The data of the delivery tasks: ids only, so no customer detail lands in {@code scheduled_tasks}.
 *
 * @param subjectId the order to dispatch or cancel, or the delivery to refresh
 * @param tenantId its restaurant
 * @param requestId the request that asked, for the logs
 */
public record DeliveryTask(UUID subjectId, UUID tenantId, String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** Books an order's delivery. */
  public static final TaskDescriptor<DeliveryTask> DISPATCH =
      TaskDescriptor.of("delivery-dispatch", DeliveryTask.class);

  /** Cancels a cancelled order's delivery. */
  public static final TaskDescriptor<DeliveryTask> CANCEL =
      TaskDescriptor.of("delivery-cancel", DeliveryTask.class);

  /** Brings a delivery up to date after a webhook. */
  public static final TaskDescriptor<DeliveryTask> REFRESH =
      TaskDescriptor.of("delivery-refresh", DeliveryTask.class);

  static DeliveryTask of(UUID subjectId) {
    return new DeliveryTask(
        subjectId, TenantTaskData.currentTenantId(), RequestIdTaskData.currentRequestId());
  }
}
