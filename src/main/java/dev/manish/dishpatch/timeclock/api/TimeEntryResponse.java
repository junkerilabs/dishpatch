package dev.manish.dishpatch.timeclock.api;

import dev.manish.dishpatch.timeclock.application.WorkWeek;
import dev.manish.dishpatch.timeclock.domain.ShiftTimes.BreakTimes;
import dev.manish.dishpatch.timeclock.domain.TimeEntry;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

/**
 * One shift.
 *
 * @param id the shift
 * @param userId who worked
 * @param name their name when it began
 * @param date the day it counts on, in the location's time zone
 * @param clockedInAt when they clocked in, or absent when nobody knows
 * @param clockedOutAt when they clocked out, or absent while they work or when nobody knows
 * @param breaks their breaks, earliest first
 * @param workedMinutes what counts as work without the unpaid breaks, so far for one that goes on
 * @param cashTips the cash tips that stand for it, or absent when nobody said any
 * @param state where it stands
 * @param problems what a manager should look at
 */
public record TimeEntryResponse(
    UUID id,
    UUID userId,
    String name,
    @Schema(description = "The day it began, on which it counts as a whole") LocalDate date,
    Instant clockedInAt,
    Instant clockedOutAt,
    List<BreakTimes> breaks,
    @Schema(
            description =
                "Work without the unpaid breaks. Every time is cut to its minute first. Only a"
                    + " FINISHED shift counts in a week's total")
        long workedMinutes,
    @Schema(description = "The cash tips declared for it; absent when nobody said any")
        BigDecimal cashTips,
    TimeEntry.State state,
    List<TimeEntry.Problem> problems) {

  static TimeEntryResponse of(TimeEntry entry, ZoneId zone, Instant now) {
    TimeEntry.State state = entry.state(now);
    boolean counts = state == TimeEntry.State.FINISHED || state == TimeEntry.State.WORKING;
    return new TimeEntryResponse(
        entry.getId(),
        entry.getUserId(),
        entry.getPersonName(),
        WorkWeek.dayOf(entry, zone),
        entry.getClockedInAt().orElse(null),
        entry.getClockedOutAt().orElse(null),
        entry.getTimes().breaks(),
        counts ? entry.getTimes().worked(now).toMinutes() : 0,
        entry.getTimes().cashTips(),
        state,
        entry.problems(now).stream().sorted().toList());
  }
}
