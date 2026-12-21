package dev.manish.dishpatch.loyalty.application;

import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * A filter of local days turned into instants: from the start of the first day to the start of the
 * day after the last, in the time zone the caller names. The last day is inclusive, unlike legacy,
 * whose date-only {@code to} dropped that day.
 *
 * @param from the first instant, or {@code null} for no start
 * @param to the first instant after the range, or {@code null} for no end
 */
public record DayRange(Instant from, Instant to) {

  /**
   * The instants of a range of local days.
   *
   * @param first the first day, or {@code null} for no start
   * @param last the last day, inclusive, or {@code null} for no end
   * @param timeZone the IANA time zone the days are counted in
   * @return the range
   * @throws DomainException {@code LOYALTY_INVALID_PERIOD} when the zone is unknown, the last day
   *     is before the first, or the last day has no next midnight in the supported dates
   */
  public static DayRange of(LocalDate first, LocalDate last, String timeZone) {
    ZoneId zone = zone(timeZone);
    if (first != null && last != null && last.isBefore(first)) {
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_INVALID_PERIOD, "The period must start on or before its end.");
    }
    try {
      return new DayRange(
          first == null ? null : first.atStartOfDay(zone).toInstant(),
          last == null ? null : last.plusDays(1).atStartOfDay(zone).toInstant());
    } catch (DateTimeException e) {
      // Days at the very end of the calendar have no next midnight to end the range on.
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_INVALID_PERIOD, "The period is outside the supported dates.");
    }
  }

  /**
   * Reads a time zone the caller named.
   *
   * @param timeZone an IANA time zone, such as {@code America/New_York}
   * @return the zone
   * @throws DomainException {@code LOYALTY_INVALID_PERIOD} when it is unknown
   */
  public static ZoneId zone(String timeZone) {
    try {
      return ZoneId.of(timeZone);
    } catch (DateTimeException e) {
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_INVALID_PERIOD, "Unknown time zone %s".formatted(timeZone));
    }
  }
}
