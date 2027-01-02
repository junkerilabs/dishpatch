package dev.manish.dishpatch.marketing.application;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/** Turns a restaurant's days into times. */
final class OfferDays {

  private OfferDays() {}

  /**
   * When a day starts.
   *
   * @param day the day
   * @param zone the restaurant's time zone
   * @return its first moment
   */
  static Instant startOf(LocalDate day, ZoneId zone) {
    return day.atStartOfDay(zone).toInstant();
  }

  /**
   * The last second of a day, so that a code still works all day.
   *
   * @param day the day
   * @param zone the restaurant's time zone
   * @return its last second
   */
  static Instant endOf(LocalDate day, ZoneId zone) {
    return startOf(day.plusDays(1), zone).minusSeconds(1);
  }
}
