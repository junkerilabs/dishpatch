package dev.manish.dishpatch.reservation.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.stream.Stream;

/**
 * The times a location's settings offer on a date, before anything is booked. Times are worked out
 * on the location's wall clock: the night the clocks go forward has no times in the skipped hour,
 * and the night they go back offers the repeated hour once, the first time round.
 */
public final class SeatingTimes {

  private SeatingTimes() {}

  /**
   * The bookable times that belong to a date, in order. A time after midnight belongs to the date
   * its seating hours started on.
   *
   * @param date the local date
   * @param rules the location's rules
   * @param week its seating hours
   * @param zone its time zone
   * @param now the current time
   * @return the times, none when the date is too far ahead or every time is too soon
   */
  public static List<Instant> on(
      LocalDate date, BookingRules rules, Collection<SeatingHours> week, ZoneId zone, Instant now) {
    if (date.isAfter(LocalDate.ofInstant(now, zone).plusDays(rules.maxDaysAhead()))) {
      return List.of();
    }
    Instant earliest = now.plus(Duration.ofMinutes(rules.minNoticeMinutes()));
    return week.stream()
        .filter(hours -> hours.day() == date.getDayOfWeek())
        .flatMap(hours -> clockTimes(date, hours, rules.slotMinutes()))
        .filter(time -> !zone.getRules().getValidOffsets(time).isEmpty())
        .map(time -> time.atZone(zone).toInstant())
        .filter(time -> !time.isBefore(earliest))
        .distinct()
        .sorted()
        .toList();
  }

  private static Stream<LocalDateTime> clockTimes(
      LocalDate date, SeatingHours hours, int slotMinutes) {
    LocalDateTime first = date.atTime(hours.firstSeatingAt());
    LocalDate lastDate =
        hours.lastSeatingAt().isBefore(hours.firstSeatingAt()) ? date.plusDays(1) : date;
    LocalDateTime last = lastDate.atTime(hours.lastSeatingAt());
    return Stream.iterate(
        first, time -> !time.isAfter(last), time -> time.plusMinutes(slotMinutes));
  }
}
