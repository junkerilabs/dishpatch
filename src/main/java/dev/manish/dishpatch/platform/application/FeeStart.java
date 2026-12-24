package dev.manish.dishpatch.platform.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.TaskDescriptor;
import dev.manish.dishpatch.platform.domain.EffectiveDatedRow;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * The data of the task that records a fee taking effect on its date (KAN-163). Nothing else happens
 * then: prices read the row in effect by themselves. A row that was moved or replaced since has
 * another task, and this one records nothing.
 *
 * @param kind which kind of fee
 * @param rowId the row; for a location's fee table, one of its rows
 * @param startsAt when it was to take effect as this task was scheduled
 */
public record FeeStart(Kind kind, UUID rowId, Instant startsAt) {

  /** The db-scheduler task. */
  public static final TaskDescriptor<FeeStart> TASK =
      TaskDescriptor.of("platform-fee-started", FeeStart.class);

  /** Which kind of fee starts. */
  public enum Kind {
    /** A Dishpatch fee tier, the platform's or a location's table. */
    TIER,
    /** A card processing rate. */
    PROCESSING_RATE
  }

  /**
   * Whether a row still starts when this task was scheduled for. The database keeps microseconds,
   * so a difference below a millisecond is none.
   *
   * @param row the row as it is now
   * @return false once it was moved
   */
  boolean isStartOf(EffectiveDatedRow row) {
    return Duration.between(startsAt, row.getEffectiveFrom()).abs().toMillis() == 0;
  }

  /**
   * Schedules the record of a fee that starts later, in the caller's transaction. One that starts
   * at once needs none: the operator's own event says so.
   *
   * @param scheduler db-scheduler's client
   * @param now the current time
   */
  void schedule(SchedulerClient scheduler, Instant now) {
    if (startsAt.isAfter(now)) {
      scheduler.scheduleIfNotExists(
          TASK.instance("%s@%d".formatted(rowId, startsAt.toEpochMilli()))
              .data(this)
              .scheduledTo(startsAt));
    }
  }
}
