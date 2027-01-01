package dev.manish.dishpatch.timeclock.api;

import dev.manish.dishpatch.timeclock.application.TimeSheets.Detail;
import dev.manish.dishpatch.timeclock.domain.PunchKind;
import dev.manish.dishpatch.timeclock.domain.ShiftTimes;
import dev.manish.dishpatch.timeclock.domain.TimeEntryChange;
import dev.manish.dishpatch.timeclock.domain.TimePunch;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * One shift, with what was pressed and every correction.
 *
 * @param entry the shift as it stands
 * @param timeZone its location's time zone
 * @param punches what the person pressed, in order
 * @param changes the corrections, earliest first
 */
public record TimeEntryDetailResponse(
    TimeEntryResponse entry, String timeZone, List<Punch> punches, List<Change> changes) {

  static TimeEntryDetailResponse of(Detail detail) {
    return new TimeEntryDetailResponse(
        TimeEntryResponse.of(detail.entry(), detail.timeZone(), detail.now()),
        detail.timeZone().getId(),
        detail.punches().stream().map(Punch::of).toList(),
        detail.changes().stream()
            .map(
                change -> Change.of(change, detail.names().getOrDefault(change.getChangedBy(), "")))
            .toList());
  }

  /**
   * Something the person pressed.
   *
   * @param kind what
   * @param at when
   * @param receivedAt when the till sent it
   * @param offline whether the till had no connection then, and so gave the time
   * @param matched false when it fitted nothing in the shift and changed no hours
   * @param cashTips the cash tips that they declared with it, or absent
   */
  @Schema(name = "TimePunch")
  public record Punch(
      PunchKind kind,
      Instant at,
      Instant receivedAt,
      boolean offline,
      boolean matched,
      BigDecimal cashTips) {

    static Punch of(TimePunch punch) {
      return new Punch(
          punch.getKind(),
          punch.getPunchedAt(),
          punch.getReceivedAt(),
          punch.isOffline(),
          punch.isMatched(),
          punch.getCashTips().orElse(null));
    }
  }

  /**
   * A correction.
   *
   * @param kind what was done
   * @param byName who did it
   * @param at when
   * @param reason why
   * @param before the times before, or absent for a shift that was added
   * @param after the times after, or absent for a shift that was removed
   */
  @Schema(name = "TimeEntryChange")
  public record Change(
      TimeEntryChange.Kind kind,
      String byName,
      Instant at,
      String reason,
      ShiftTimes before,
      ShiftTimes after) {

    static Change of(TimeEntryChange change, String byName) {
      return new Change(
          change.getKind(),
          byName,
          change.getChangedAt(),
          change.getReason(),
          change.getTimesBefore().orElse(null),
          change.getTimesAfter().orElse(null));
    }
  }
}
