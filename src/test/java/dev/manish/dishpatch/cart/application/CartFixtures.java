package dev.manish.dishpatch.cart.application;

import dev.manish.dishpatch.location.domain.Coordinates;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.OpeningWindow;
import dev.manish.dishpatch.location.domain.OrderingRules;
import dev.manish.dishpatch.location.domain.PostalAddress;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Currency;
import java.util.List;

/** Locations that take orders around the clock, for the cart checks' database tests. */
final class CartFixtures {

  /** The tables the cart tests write to, children first. */
  static final List<String> TABLES =
      List.of(
          "menu_revisions",
          "menu_item_modifier_groups",
          "menu_modifier_choice_locations",
          "menu_modifier_choices",
          "menu_modifier_groups",
          "menu_item_location_overrides",
          "menu_items",
          "menu_categories",
          "delivery_zones",
          "location_hours",
          "locations");

  /** A point inside {@link #ZONE}. */
  static final Coordinates INSIDE = new Coordinates(30.27, -97.74);

  /** A point outside {@link #ZONE}. */
  static final Coordinates OUTSIDE = new Coordinates(30.40, -97.74);

  /** A square around downtown Austin. */
  static final List<Coordinates> ZONE =
      List.of(
          new Coordinates(30.26, -97.75),
          new Coordinates(30.26, -97.73),
          new Coordinates(30.28, -97.73),
          new Coordinates(30.28, -97.75));

  private CartFixtures() {}

  /**
   * A location open every hour of every day, with no last-order buffer, so a test never meets
   * closing time.
   *
   * @param slug the location's URL name
   * @param rules its ordering rules
   * @return the location, not yet saved
   */
  static Location openAllWeek(String slug, OrderingRules rules) {
    Location location =
        new Location(
            slug,
            "Main",
            new PostalAddress("1 Congress Ave", null, "Austin", "TX", "78701", "US"),
            "+15125550123",
            ZoneId.of("America/Chicago"),
            Currency.getInstance("USD"),
            "M-");
    location.replaceWeeklyHours(
        Arrays.stream(DayOfWeek.values())
            .map(day -> new OpeningWindow(day, LocalTime.MIDNIGHT, LocalTime.MIDNIGHT))
            .toList());
    location.changeOrderingRules(rules);
    return location;
  }

  /**
   * Ordering rules with the given minimums, pickup and delivery on, a flat 3.00 delivery fee and no
   * last-order buffer.
   *
   * @param minimum the general minimum order
   * @param pickupMinimum the pickup minimum, or null
   * @param deliveryMinimum the delivery minimum, or null
   * @return the rules
   */
  static OrderingRules rules(
      BigDecimal minimum, BigDecimal pickupMinimum, BigDecimal deliveryMinimum) {
    BigDecimal zero = new BigDecimal("0.00");
    return new OrderingRules(
        zero,
        zero,
        new BigDecimal("3.00"),
        minimum,
        pickupMinimum,
        deliveryMinimum,
        30,
        null,
        null,
        0,
        true,
        true);
  }
}
