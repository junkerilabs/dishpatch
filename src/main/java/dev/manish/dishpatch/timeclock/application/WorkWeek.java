package dev.manish.dishpatch.timeclock.application;

import dev.manish.dishpatch.timeclock.domain.TimeEntry;
import dev.manish.dishpatch.timeclock.domain.WeekRules;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * One person's work in one week. A shift counts whole on the day and in the week it began, also
 * when it goes on past midnight. Only shifts with a beginning and an end count: a missing time adds
 * nothing until a manager fills it in.
 *
 * @param from the first day of the week
 * @param shifts the shifts that began in it, earliest first
 * @param worked what counts as work, paid breaks included
 * @param paidBreaks the time on paid breaks
 * @param unpaidBreaks the time on unpaid breaks
 * @param notCounted how many shifts have no beginning or no end, those of today among them
 */
public record WorkWeek(
    LocalDate from,
    List<TimeEntry> shifts,
    Duration worked,
    Duration paidBreaks,
    Duration unpaidBreaks,
    int notCounted) {

  /** Keeps a copy of the shifts. */
  public WorkWeek {
    shifts = List.copyOf(shifts);
  }

  /**
   * Adds up a week.
   *
   * @param from its first day
   * @param all one person's shifts, of other weeks too
   * @param zone the location's time zone
   * @param now the time
   * @return the week
   */
  static WorkWeek of(LocalDate from, Collection<TimeEntry> all, ZoneId zone, Instant now) {
    List<TimeEntry> shifts =
        all.stream()
            .filter(entry -> {
              LocalDate day = dayOf(entry, zone);
              return !day.isBefore(from) && day.isBefore(from.plusWeeks(1));
            })
            .toList();
    List<TimeEntry> counted =
        shifts.stream().filter(entry -> entry.state(now) == TimeEntry.State.FINISHED).toList();
    return new WorkWeek(
        from,
        shifts,
        sum(counted, entry -> entry.getTimes().worked(now)),
        sum(counted, entry -> entry.getTimes().onBreak(true, now)),
        sum(counted, entry -> entry.getTimes().onBreak(false, now)),
        (int) shifts.stream().filter(entry -> !entry.isRemoved()).count() - counted.size());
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
   * The part of the week's work that is overtime.
   *
   * @param rules how the location counts
   * @return zero while the location counts none
   */
  public Duration overtime(WeekRules rules) {
    return rules.overtime(worked);
  }

  /**
   * The cash tips that the person declared in the week.
   *
   * @return the sum, or null when they never said any
   */
  public @Nullable BigDecimal cashTips() {
    return shifts.stream()
        .filter(entry -> !entry.isRemoved())
        .map(entry -> entry.getTimes().cashTips())
        .filter(Objects::nonNull)
        .reduce(BigDecimal::add)
        .orElse(null);
  }

  private static Duration sum(List<TimeEntry> shifts, Function<TimeEntry, Duration> part) {
    return shifts.stream().map(part).reduce(Duration.ZERO, Duration::plus);
  }
}
