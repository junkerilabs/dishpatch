package dev.manish.dishpatch.timeclock.application;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.timeclock.domain.TimeClockErrorCode;
import dev.manish.dishpatch.timeclock.domain.WeekRules;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Some days in a row, such as a pay period.
 *
 * @param first the first day
 * @param last the last day, which belongs to them
 */
public record Days(LocalDate first, LocalDate last) {

  /**
   * Whether a day is one of them.
   *
   * @param day the day
   * @return true from the first to the last
   */
  public boolean contain(LocalDate day) {
    return !day.isBefore(first) && !day.isAfter(last);
  }

  /** When they begin. */
  Instant start(ZoneId zone) {
    return first.atStartOfDay(zone).toInstant();
  }

  /** When they are over. */
  Instant end(ZoneId zone) {
    return last.plusDays(1).atStartOfDay(zone).toInstant();
  }

  /** The whole weeks that have one of these days. */
  Days wholeWeeks(WeekRules rules) {
    return new Days(rules.startOfWeek(first), rules.startOfWeek(last).plusWeeks(1).minusDays(1));
  }

  /** The first day of each week that has one of these days. */
  List<LocalDate> weeks(WeekRules rules) {
    return Stream.iterate(
            rules.startOfWeek(first), week -> !week.isAfter(last), week -> week.plusWeeks(1))
        .toList();
  }

  /**
   * The days that somebody asked a time sheet for: any from a first to a last one, or some whole
   * weeks.
   *
   * @param from the first day, or any day of the first week; null for this week
   * @param to the last day, or null for whole weeks
   * @param weeks how many weeks, when there is no last day
   */
  public record Asked(@Nullable LocalDate from, @Nullable LocalDate to, int weeks) {

    /**
     * The days that are meant at a location.
     *
     * @param rules how it counts a week
     * @param today its day now
     * @return the days
     * @throws DomainException with {@link TimeClockErrorCode#DATES_NOT_ACCEPTED} when the last day
     *     comes without a first one, before it or more than 12 months after it
     */
    Days at(WeekRules rules, LocalDate today) {
      if (to == null) {
        LocalDate start = rules.startOfWeek(from == null ? today : from);
        return new Days(start, start.plusWeeks(weeks).minusDays(1));
      }
      if (from == null || to.isBefore(from) || !to.isBefore(from.plusYears(1))) {
        throw new DomainException(
            TimeClockErrorCode.DATES_NOT_ACCEPTED,
            "Give a first and a last day, 12 months apart at most");
      }
      return new Days(from, to);
    }
  }
}
