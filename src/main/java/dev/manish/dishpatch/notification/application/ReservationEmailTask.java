package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.notification.domain.ReservationEmail;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.time.Instant;
import java.util.UUID;

/**
 * Sends one email about a reservation (KAN-303, KAN-305). The data holds no personal details; the
 * address is read when the task runs.
 *
 * @param reservationId the reservation
 * @param email what the email says
 * @param startsAt when the party was expected when the task was scheduled
 * @param tenantId its restaurant
 * @param requestId the request that caused it, for the logs
 */
public record ReservationEmailTask(
    UUID reservationId, ReservationEmail email, Instant startsAt, UUID tenantId, String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<ReservationEmailTask> TASK =
      TaskDescriptor.of("notification-reservation-email", ReservationEmailTask.class);

  static ReservationEmailTask of(UUID reservationId, ReservationEmail email, Instant startsAt) {
    return new ReservationEmailTask(
        reservationId,
        email,
        startsAt,
        TenantTaskData.currentTenantId(),
        RequestIdTaskData.currentRequestId());
  }
}
