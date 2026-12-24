package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.notification.domain.InquiryEmail;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.util.UUID;

/**
 * Sends one email about a guest's message (KAN-314). The data holds ids only; the addresses are
 * read when the task runs.
 *
 * @param messageId the message
 * @param email who is told
 * @param tenantId its restaurant
 * @param requestId the request that caused it, for the logs
 */
public record ContactMessageEmailTask(
    UUID messageId, InquiryEmail email, UUID tenantId, String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<ContactMessageEmailTask> TASK =
      TaskDescriptor.of("notification-contact-message-email", ContactMessageEmailTask.class);
}
