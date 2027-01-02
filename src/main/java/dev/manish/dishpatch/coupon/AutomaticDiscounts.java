package dev.manish.dishpatch.coupon;

import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The discounts that come off an order by themselves. One dish gets one of them at most, a discount
 * on the whole order is the only one of its order, and among what fits the guest gets what saves
 * the most.
 */
public interface AutomaticDiscounts {

  /**
   * Whether a location has a discount at all, so that most orders need no more than this look.
   *
   * @param locationId the location
   * @param till whether staff take the order; false for the website and the app
   * @return true when one is switched on, whatever its hours and dates
   */
  boolean anyAt(UUID locationId, boolean till);

  /**
   * Works out what comes off an order. It saves nothing and uses nothing up.
   *
   * @param order the order as it is now
   * @return the discounts and what each line gets
   */
  AppliedDiscounts on(DiscountedOrder order);

  /**
   * An order that discounts are worked out for.
   *
   * @param locationId its location
   * @param zone the location's time zone
   * @param till whether staff took it
   * @param lines its lines, all in one currency; none gets nothing
   * @param given what the order got before; its terms stay for what was ordered while they held
   */
  record DiscountedOrder(
      UUID locationId,
      ZoneId zone,
      boolean till,
      List<Line> lines,
      List<AppliedDiscounts.Applied> given) {

    /** Requires every part and copies the lists. */
    public DiscountedOrder {
      Objects.requireNonNull(locationId, "locationId");
      Objects.requireNonNull(zone, "zone");
      lines = List.copyOf(lines);
      given = List.copyOf(given);
    }
  }

  /**
   * One line of the order.
   *
   * @param itemId the dish, or {@code null} for something that is not on the menu
   * @param categoryId the dish's category, or {@code null}
   * @param basePrice one of it without its extras
   * @param unitPrice one of it with them
   * @param staffOff what staff took off the line; such a dish has its discount already
   * @param ordered when its dishes were ordered, at least one entry
   */
  record Line(
      @Nullable UUID itemId,
      @Nullable UUID categoryId,
      Money basePrice,
      Money unitPrice,
      Money staffOff,
      List<Ordered> ordered) {

    /** Requires the amounts and copies the list. */
    public Line {
      Objects.requireNonNull(basePrice, "basePrice");
      Objects.requireNonNull(unitPrice, "unitPrice");
      Objects.requireNonNull(staffOff, "staffOff");
      ordered = List.copyOf(ordered);
    }

    /**
     * How many of the dish the line has.
     *
     * @return the quantity
     */
    public int quantity() {
      return ordered.stream().mapToInt(Ordered::units).sum();
    }
  }

  /**
   * Some of a line's dishes that were ordered at once.
   *
   * @param at when
   * @param units how many
   */
  record Ordered(Instant at, int units) {}
}
