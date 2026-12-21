package dev.manish.dishpatch.loyalty.domain;

import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * The facts about an order that the loyalty rules read, taken when the order is priced: where and
 * when, what it costs after the coupon, and its lines. Amounts exclude tax, tip and fees, which
 * never earn points.
 *
 * @param locationId the location the order is for
 * @param zone the location's time zone, in which a campaign's days of the week are read
 * @param placedAt when the order is priced or placed
 * @param subtotalAfterCoupon the subtotal less the coupon, zero or more
 * @param loyaltyDiscount what points or a reward take off; zero when the member spends nothing
 * @param lines the order's lines, in one currency
 */
public record OrderSnapshot(
    UUID locationId,
    ZoneId zone,
    Instant placedAt,
    Money subtotalAfterCoupon,
    Money loyaltyDiscount,
    List<Line> lines) {

  /**
   * Checks the snapshot and copies the lines.
   *
   * @throws IllegalArgumentException if an amount is negative or the currencies differ
   */
  public OrderSnapshot {
    Objects.requireNonNull(locationId, "locationId");
    Objects.requireNonNull(zone, "zone");
    Objects.requireNonNull(placedAt, "placedAt");
    lines = List.copyOf(lines);
    if (subtotalAfterCoupon.isNegative()
        || loyaltyDiscount.isNegative()
        || !subtotalAfterCoupon.currency().equals(loyaltyDiscount.currency())) {
      throw new IllegalArgumentException("Order amounts must be zero or more, in one currency");
    }
  }

  /**
   * What the customer pays toward points: the subtotal after the coupon less the loyalty discount,
   * never below zero.
   *
   * @return the amount
   */
  public Money paidAmount() {
    Money paid = subtotalAfterCoupon.minus(loyaltyDiscount);
    return paid.isNegative() ? Money.zero(paid.currency()) : paid;
  }

  /**
   * How many units of the given items the order has.
   *
   * @param menuItemIds the items
   * @return the total quantity of lines for those items
   */
  public int quantityOf(Collection<UUID> menuItemIds) {
    return lines.stream()
        .filter(line -> menuItemIds.contains(line.menuItemId()))
        .mapToInt(Line::quantity)
        .sum();
  }

  /**
   * One line of the order.
   *
   * @param menuItemId the item
   * @param quantity how many, at least 1
   * @param basePrice the price of one item without its modifiers
   */
  public record Line(UUID menuItemId, int quantity, Money basePrice) {

    /**
     * Checks the line.
     *
     * @throws IllegalArgumentException if the quantity is under 1 or the price negative
     */
    public Line {
      Objects.requireNonNull(menuItemId, "menuItemId");
      if (quantity < 1 || basePrice.isNegative()) {
        throw new IllegalArgumentException("A line needs a quantity of 1 or more and a price");
      }
    }
  }
}
