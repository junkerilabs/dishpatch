package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.OrderChannel;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * What an order list query keeps (KAN-97). Unset filters are {@code null}. The list is newest
 * first, and a page after another starts below the last order it showed.
 *
 * @param everyLocation whether orders at every location are in scope, as for an owner or a customer
 * @param locationIds the locations in scope when not every one
 * @param customerId only this customer's orders, or null
 * @param locationId only this location, or null
 * @param statuses any of these statuses, or empty for every status
 * @param fulfillment only pickup, delivery or for here, or null
 * @param channel only orders placed here, or null
 * @param placedFrom only orders placed at or after this, or null
 * @param placedTo only orders placed before this, or null
 * @param orderNumber only the order with this number, or null
 * @param unpaid only orders still to be paid at the restaurant (KAN-375)
 * @param text the order number or person to find, or null
 * @param afterPlacedAt start below the order placed at this time, or null for the first page
 * @param afterId with {@code afterPlacedAt}, the id of the last order the previous page showed
 */
public record OrderSearch(
    boolean everyLocation,
    Set<UUID> locationIds,
    UUID customerId,
    UUID locationId,
    Set<OrderStatus> statuses,
    Fulfillment fulfillment,
    OrderChannel channel,
    Instant placedFrom,
    Instant placedTo,
    String orderNumber,
    boolean unpaid,
    Text text,
    Instant afterPlacedAt,
    UUID afterId) {

  /** Copies the locations; an empty set would match nothing, so it holds a placeholder id. */
  public OrderSearch {
    Objects.requireNonNull(locationIds, "locationIds");
    statuses = Set.copyOf(statuses);
    locationIds = locationIds.isEmpty() ? Set.of(new UUID(0, 0)) : Set.copyOf(locationIds);
  }

  /**
   * An order number or the person who ordered, as {@code LIKE} patterns whose escape character is a
   * backslash. An order that matches any of them is kept.
   *
   * @param pattern finds a lower-case order number or guest's name
   * @param emailPattern finds a guest's email
   * @param phonePattern finds a guest's phone number; empty for none
   * @param customerIds signed-in customers whose name or email matches
   */
  public record Text(
      String pattern, String emailPattern, String phonePattern, Set<UUID> customerIds) {

    /** Copies the customers. */
    public Text {
      customerIds = Set.copyOf(customerIds);
    }

    /** Leaves out what was typed, which may be somebody's contact details. */
    @Override
    public String toString() {
      return "Text[]";
    }
  }
}
