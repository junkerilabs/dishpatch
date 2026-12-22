package dev.manish.dishpatch.loyalty.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.time.LocalDate;
import java.util.UUID;

/**
 * The data of one tenant's nightly loyalty run (KAN-132). The task's instance id is the tenant and
 * the day, so the run for a day is scheduled once.
 *
 * @param tenantId the tenant
 * @param day the day the run is for, in UTC
 */
public record NightlyTask(UUID tenantId, LocalDate day) implements TenantTaskData {

  /** The db-scheduler task that runs one tenant's nightly work. */
  public static final TaskDescriptor<NightlyTask> TASK =
      TaskDescriptor.of("loyalty-nightly-tenant", NightlyTask.class);

  /**
   * The task's instance id: one run per tenant and day.
   *
   * @return the id
   */
  String instanceId() {
    return "%s-%s".formatted(tenantId, day);
  }
}
