package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.notification.application.ProgramWarnings.Stopped;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import dev.manish.dishpatch.shared.security.DeviceKind;
import java.time.Instant;
import java.util.UUID;

/**
 * Tells one owner that a paired program stopped (KAN-440).
 *
 * @param locationId its location
 * @param programId the program
 * @param programName what the restaurant calls it
 * @param kind what it does
 * @param since when it was last heard, or first said that something was wrong
 * @param problem what it said, or empty when it is silent
 * @param ownerId the owner to tell
 * @param tenantId the restaurant
 * @param requestId the run that noticed it, for the logs
 */
public record ProgramStoppedTask(
    UUID locationId,
    UUID programId,
    String programName,
    DeviceKind kind,
    Instant since,
    String problem,
    UUID ownerId,
    UUID tenantId,
    String requestId)
    implements TenantTaskData, RequestIdTaskData {

  /** The task's name and data type. */
  public static final TaskDescriptor<ProgramStoppedTask> TASK =
      TaskDescriptor.of("notification-program-stopped", ProgramStoppedTask.class);

  static ProgramStoppedTask of(Stopped stop, UUID ownerId) {
    return new ProgramStoppedTask(
        stop.program().locationId(),
        stop.program().id(),
        stop.program().name(),
        stop.program().kind(),
        stop.since(),
        stop.problem().orElse(""),
        ownerId,
        TenantTaskData.currentTenantId(),
        RequestIdTaskData.currentRequestId());
  }

  String instanceId() {
    return "%s:%d:%s".formatted(programId, since.toEpochMilli(), ownerId);
  }
}
