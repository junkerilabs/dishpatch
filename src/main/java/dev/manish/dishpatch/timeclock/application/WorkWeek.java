package dev.manish.dishpatch.timeclock.application;

import dev.manish.dishpatch.timeclock.domain.ShiftTimes;
import dev.manish.dishpatch.timeclock.domain.TimeEntry;
import dev.manish.dishpatch.timeclock.domain.WeekRules;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * One person's work in one week, or in those of its days that a time sheet covers. A shift counts
 * whole on the day and in the week it began, also when it goes on past midnight. Only shifts with a
 * beginning and an end count: a missing time adds nothing until a manager fills it in.
 *
 * <p>Overtime goes by the whole week, also when the time sheet covers a part of it. It lands on the
 * shift with which the week goes over the limit, and on those after it, so the parts of a week add
 * up to the week.
 *
 * @param from the first day of the week
 * @param shifts the shifts that began in it, earliest first
 * @param worked what counts as work, paid breaks included
 * @param overtime the part of it that is overtime; zero while the location counts none
 * @param paidBreaks the time on paid breaks
 * @param unpaidBreaks the time on unpaid breaks
 */
public record WorkWeek(
    LocalDate from,
    List<WorkedShift> shifts,
    Duration worked,
    Duration overtime,
    Duration paidBreaks,
    Duration unpaidBreaks) {

  /** Keeps a copy of the shifts. */
  public WorkWeek {
    shifts = List.copyOf(shifts);
  }

  /**
   * Adds up a whole week.
   *
   * @param from its first day
   * @param all one person's shifts, earliest first, of other weeks too
   * @param zone the location's time zone
   * @param rules how the location counts
   * @param now the time
   * @return the week
   */
  static WorkWeek of(
      LocalDate from, Collection<TimeEntry> all, ZoneId zone, WeekRules rules, Instant now) {
    Days week = new Days(from, from.plusWeeks(1).minusDays(1));
    List<WorkedShift> shifts = new ArrayList<>();
    Duration before = Duration.ZERO;
    for (TimeEntry entry : all) {
      if (week.contain(dayOf(entry, zone))) {
        boolean counted = entry.state(now) == TimeEntry.State.FINISHED;
        Duration worked = counted ? entry.getTimes().worked(now) : Duration.ZERO;
        shifts.add(new WorkedShift(entry, counted, worked, rules.overtime(before, worked)));
        before = before.plus(worked);
      }
    }
    return addUp(from, shifts, now);
  }

  /** The same week with the shifts of some days alone. */
  WorkWeek within(Days days, ZoneId zone, Instant now) {
    return addUp(
        from,
        shifts.stream().filter(shift -> days.contain(dayOf(shift.entry(), zone))).toList(),
        now);
  }

  /**
   * Adds up some shifts of one person, such as those of a row in a file.
   *
   * @param from the first day they count for
   * @param shifts the shifts, earliest first
   * @param now the time
   * @return what they add up to
   */
  public static WorkWeek addUp(LocalDate from, List<WorkedShift> shifts, Instant now) {
    return new WorkWeek(
        from,
        shifts,
        sum(shifts.stream().map(WorkedShift::worked)),
        sum(shifts.stream().map(WorkedShift::overtime)),
        breaks(shifts, times -> times.onBreak(true, now)),
        breaks(shifts, times -> times.onBreak(false, now)));
  }

  /**
   * The day a shift counts on.
   *
   * @param entry the shift
   * @param zone the location's time zone
   * @return the day it began
   */
  public static LocalDate dayOf(TimeEntry entry, ZoneId zone) {
    return LocalDate.ofInstant(entry.getStartedAt(), zone);
  }

  /**
   * How many shifts have no beginning or no end, those of today among them.
   *
   * @return the shifts that add nothing yet; removed ones are not among them
   */
  public int notCounted() {
    return (int)
        shifts.stream().filter(shift -> !shift.counted() && !shift.entry().isRemoved()).count();
  }

  /**
   * The cash tips that the person declared in the week.
   *
   * @return the sum, or null when they never said any
   */
  public @Nullable BigDecimal cashTips() {
    return shifts.stream()
        .map(WorkedShift::entry)
        .filter(entry -> !entry.isRemoved())
        .map(entry -> entry.getTimes().cashTips())
        .filter(Objects::nonNull)
        .reduce(BigDecimal::add)
        .orElse(null);
  }

  private static Duration breaks(List<WorkedShift> shifts, Function<ShiftTimes, Duration> part) {
    return sum(
        shifts.stream()
            .filter(WorkedShift::counted)
            .map(shift -> part.apply(shift.entry().getTimes())));
  }

  private static Duration sum(Stream<Duration> parts) {
    return parts.reduce(Duration.ZERO, Duration::plus);
  }
}
