package dev.manish.dishpatch.order.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Adds up one location's day again after one of its orders changed (KAN-186).
 *
 * @param locationId the location
 * @param day the local day
 * @param tenantId the restaurant
 * @param requestId the request that changed the order, for the logs
 */
public record SalesDayTask(UUID locationId, LocalDate day, UUID tenantId, String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<SalesDayTask> TASK =
      TaskDescriptor.of("sales-day", SalesDayTask.class);

  static SalesDayTask of(UUID locationId, LocalDate day) {
    return new SalesDayTask(
        locationId, day, TenantTaskData.currentTenantId(), RequestIdTaskData.currentRequestId());
  }

  String instanceId() {
    return "%s:%s".formatted(locationId, day);
  }
}
