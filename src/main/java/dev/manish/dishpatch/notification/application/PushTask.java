package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.notification.domain.PushKind;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.time.Instant;
import java.util.UUID;

/**
 * Tells phones about one thing that happened (KAN-371, KAN-414). The data holds ids only; the words
 * and the phones are read when the task runs.
 *
 * @param kind what happened
 * @param subjectId the order, booking, printer or dispute it happened to
 * @param at since when it is worth telling; it is dropped once it is old news
 * @param requestedTime the time an order was moved to; {@code null} for everything else
 * @param tenantId the restaurant
 * @param requestId the request that made it happen, for the logs
 */
public record PushTask(
    PushKind kind,
    UUID subjectId,
    Instant at,
    Instant requestedTime,
    UUID tenantId,
    String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<PushTask> TASK =
      TaskDescriptor.of("notification-push", PushTask.class);

  static PushTask of(PushKind kind, UUID subjectId, Instant at, Instant requestedTime) {
    return new PushTask(
        kind,
        subjectId,
        at,
        requestedTime,
        TenantTaskData.currentTenantId(),
        RequestIdTaskData.currentRequestId());
  }
}
