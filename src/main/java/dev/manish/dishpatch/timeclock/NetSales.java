package dev.manish.dishpatch.timeclock;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Currency;
import java.util.Map;
import java.util.UUID;

/**
 * What a location sold, for its labor cost beside it (KAN-513). Orders depend on the time clock for
 * the cash tips, so they implement this instead of being asked.
 */
public interface NetSales {

  /**
   * The sales of each day: food and drink after discounts, before tax, tips and fees, as the sales
   * reports have them.
   *
   * @param locationId the location
   * @param zone its time zone
   * @param currency its currency; orders in another one are left out
   * @param from the first day
   * @param to the last day
   * @return the sales of each day that had any
   */
  Map<LocalDate, BigDecimal> byDay(
      UUID locationId, ZoneId zone, Currency currency, LocalDate from, LocalDate to);
}
