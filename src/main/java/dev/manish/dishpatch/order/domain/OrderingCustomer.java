package dev.manish.dishpatch.order.domain;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.pricing.Fulfillment;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * A customer and what their orders come to.
 *
 * @param id their first order, which stands for them in links so that no email is in an address
 * @param userId their account, or empty when they only ordered as a guest
 * @param name their account's name, or the one on their latest guest order; null when staff took
 *     that one without a name
 * @param email their email
 * @param phone the phone number on their latest guest order, or empty when they had none
 * @param orders how many of their orders count as sales
 * @param ordersInCurrency how many of those are in the currency asked for
 * @param spent what those came to, less refunds
 * @param firstOrderAt when they first ordered
 * @param lastOrderAt when they last ordered
 */
public record OrderingCustomer(
    UUID id,
    Optional<UUID> userId,
    String name,
    String email,
    Optional<String> phone,
    int orders,
    int ordersInCurrency,
    BigDecimal spent,
    Instant firstOrderAt,
    Instant lastOrderAt) {

  /** Leaves the contact details out of logs. */
  @Override
  public String toString() {
    return "OrderingCustomer[id=%s]".formatted(id);
  }

  /**
   * How many customers each segment has.
   *
   * @param all everyone
   * @param newThisMonth those who first ordered this month
   * @param regulars those who order often
   * @param notSeenLately those who have not ordered for a while
   * @param members those in the rewards program
   */
  public record SegmentCounts(
      long all, long newThisMonth, long regulars, long notSeenLately, long members) {

    /** No customers. */
    public static final SegmentCounts NONE = new SegmentCounts(0, 0, 0, 0, 0);
  }

  /**
   * An item a customer orders.
   *
   * @param menuItemId the item
   * @param name its name on their orders
   * @param ordered how many they ordered
   */
  public record Favorite(UUID menuItemId, String name, int ordered) {}

  /**
   * One of a customer's orders.
   *
   * @param id the order
   * @param orderNumber its number
   * @param locationId its location
   * @param status where it stands
   * @param fulfillment pickup, delivery or for here
   * @param placedAt when it was placed
   * @param total what it came to
   * @param refunded what was given back
   * @param currency the currency of the amounts
   */
  public record RecentOrder(
      UUID id,
      String orderNumber,
      UUID locationId,
      OrderStatus status,
      Fulfillment fulfillment,
      Instant placedAt,
      BigDecimal total,
      BigDecimal refunded,
      String currency) {}

  /**
   * Where a delivery went.
   *
   * @param line1 the street
   * @param line2 the apartment or the like, or {@code null}
   * @param city the city
   * @param region the state
   * @param postalCode the ZIP code
   * @param countryCode the two-letter country code
   */
  public record LastAddress(
      String line1,
      String line2,
      String city,
      String region,
      String postalCode,
      String countryCode) {

    /** Leaves the address out of logs. */
    @Override
    public String toString() {
      return "LastAddress[]";
    }
  }
}
