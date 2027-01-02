package dev.manish.dishpatch.marketing.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.util.UUID;

/**
 * Sends one planned email, or reminds its guest of a code that ends soon (KAN-515).
 *
 * @param sendId the planned email
 * @param tenantId its restaurant
 */
public record AutomaticEmailTask(UUID sendId, UUID tenantId) implements TenantTaskData {

  /** Sends the email. */
  public static final TaskDescriptor<AutomaticEmailTask> SEND =
      TaskDescriptor.of("marketing-automatic-email", AutomaticEmailTask.class);

  /** Reminds of its code. */
  public static final TaskDescriptor<AutomaticEmailTask> REMIND =
      TaskDescriptor.of("marketing-offer-reminder", AutomaticEmailTask.class);
}
