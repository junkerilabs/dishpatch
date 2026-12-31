package dev.manish.dishpatch.shared.mcp;

import dev.manish.dishpatch.shared.security.StaffMember;
import java.time.ZoneId;
import java.util.Currency;

/**
 * The time zone and currency for what belongs to the whole restaurant and to no one location, such
 * as its rewards program, its coupons and its activity log. The location module knows them.
 */
public interface RestaurantDefaults {

  /**
   * What most of a person's locations use.
   *
   * @param person who is asking
   * @return the time zone and currency; UTC and dollars for someone with no location
   */
  Defaults of(StaffMember person);

  /**
   * How to tell the restaurant's times and money.
   *
   * @param timeZone the zone days are counted in
   * @param currency the currency of amounts
   */
  record Defaults(ZoneId timeZone, Currency currency) {}
}
