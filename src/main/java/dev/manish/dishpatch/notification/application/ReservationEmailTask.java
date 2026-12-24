package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.notification.domain.ReservationEmail;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.util.UUID;

/**
 * Emails a guest about their reservation (KAN-303). The data holds ids only; the address is read
 * when the task runs.
 *
 * @param reservationId the reservation
 * @param email what the email says
 * @param tenantId its restaurant
 * @param requestId the request that caused it, for the logs
 */
public record ReservationEmailTask(
    UUID reservationId, ReservationEmail email, UUID tenantId, String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<ReservationEmailTask> TASK =
      TaskDescriptor.of("notification-reservation-email", ReservationEmailTask.class);

  static ReservationEmailTask of(UUID reservationId, ReservationEmail email) {
    return new ReservationEmailTask(
        reservationId,
        email,
        TenantTaskData.currentTenantId(),
        RequestIdTaskData.currentRequestId());
  }
}
