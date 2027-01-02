package dev.manish.dishpatch.timeclock.api;

import dev.manish.dishpatch.timeclock.application.TimeClock.MyClock;
import dev.manish.dishpatch.timeclock.application.WorkWeek;
import dev.manish.dishpatch.timeclock.domain.ShiftTimes.BreakTimes;
import dev.manish.dishpatch.timeclock.domain.TimeEntry;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * A person's own clock.
 *
 * @param current the shift they have not ended, or absent when they are not clocked in
 * @param paidBreaks whether the till offers a paid break
 * @param unpaidBreaks whether the till offers an unpaid break
 * @param asksCashTips whether to ask for the cash tips of the shift when they clock out
 * @param weeks their hours at the till's location, this week first and then the last one
 */
public record MyTimeClockResponse(
    CurrentShift current,
    boolean paidBreaks,
    boolean unpaidBreaks,
    boolean asksCashTips,
    List<MyWeek> weeks) {

  static MyTimeClockResponse of(MyClock clock) {
    TimeEntry open = clock.open();
    return new MyTimeClockResponse(
        open == null ? null : CurrentShift.of(open, clock.elsewhere(), clock.now()),
        clock.rules().paidBreaks(),
        clock.rules().unpaidBreaks(),
        clock.rules().asksCashTips(),
        clock.weeks().stream().map(week -> MyWeek.of(week, clock.now())).toList());
  }

  /**
   * The shift a person has not ended.
   *
   * @param clockedInAt when they clocked in
   * @param locationName where, when it is not at the till's location
   * @param onBreak the break they are on, or absent
   * @param forgotten whether it is so long ago that they most likely forgot to clock out; they may
   *     then clock in again, and a manager fills in when that shift ended
   * @param workedMinutes what they worked so far
   */
  public record CurrentShift(
      Instant clockedInAt,
      @Schema(description = "Absent when it is the till's own location") String locationName,
      BreakTimes onBreak,
      boolean forgotten,
      long workedMinutes) {

    static CurrentShift of(TimeEntry open, String elsewhere, Instant now) {
      return new CurrentShift(
          open.getClockedInAt().orElse(null),
          elsewhere,
          open.getTimes().breaks().stream()
              .filter(each -> each.endedAt() == null)
              .findFirst()
              .orElse(null),
          open.state(now) == TimeEntry.State.NO_CLOCK_OUT,
          open.getTimes().worked(now).toMinutes());
    }
  }

  /**
   * One week of a person's hours.
   *
   * @param from its first day
   * @param workedMinutes what counts so far: shifts with a beginning and an end
   * @param shifts the shifts, earliest first
   */
  public record MyWeek(LocalDate from, long workedMinutes, List<MyShift> shifts) {

    static MyWeek of(WorkWeek week, Instant now) {
      return new MyWeek(
          week.from(),
          week.worked().toMinutes(),
          week.shifts().stream().map(shift -> MyShift.of(shift.entry(), now)).toList());
    }
  }

  /**
   * One of a person's own shifts.
   *
   * @param clockedInAt when they clocked in, or absent when nobody knows
   * @param clockedOutAt when they clocked out, or absent
   * @param workedMinutes what counts as work
   * @param state where it stands
   */
  public record MyShift(
      Instant clockedInAt, Instant clockedOutAt, long workedMinutes, TimeEntry.State state) {

    static MyShift of(TimeEntry shift, Instant now) {
      return new MyShift(
          shift.getClockedInAt().orElse(null),
          shift.getClockedOutAt().orElse(null),
          shift.getTimes().worked(now).toMinutes(),
          shift.state(now));
    }
  }
}
