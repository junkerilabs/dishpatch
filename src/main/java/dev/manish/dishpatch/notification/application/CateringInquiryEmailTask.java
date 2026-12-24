package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.notification.domain.InquiryEmail;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.util.UUID;

/**
 * Sends one email about a catering inquiry (KAN-300). The data holds ids only; the addresses are
 * read when the task runs.
 *
 * @param inquiryId the inquiry
 * @param email who is told
 * @param tenantId its restaurant
 * @param requestId the request that caused it, for the logs
 */
public record CateringInquiryEmailTask(
    UUID inquiryId, InquiryEmail email, UUID tenantId, String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<CateringInquiryEmailTask> TASK =
      TaskDescriptor.of("notification-catering-inquiry-email", CateringInquiryEmailTask.class);
}
