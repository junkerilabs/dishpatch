package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import java.util.UUID;

/**
 * Tells one operator that a restaurant asked for a design change (KAN-312). It names no tenant, so
 * the email goes through the platform's own SMTP account and not the restaurant's.
 *
 * @param designRequestId the design request
 * @param operatorId the operator to tell
 * @param requestId the HTTP request that sent it, for the logs
 */
public record DesignRequestAlertTask(UUID designRequestId, UUID operatorId, String requestId)
    implements RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<DesignRequestAlertTask> TASK =
      TaskDescriptor.of("notification-design-request", DesignRequestAlertTask.class);
}
