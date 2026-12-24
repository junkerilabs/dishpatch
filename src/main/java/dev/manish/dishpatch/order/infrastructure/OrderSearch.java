package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.pricing.Fulfillment;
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
 * @param fulfillment only pickup or delivery, or null
 * @param placedFrom only orders placed at or after this, or null
 * @param placedTo only orders placed before this, or null
 * @param orderNumber only the order with this number, or null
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
    Instant placedFrom,
    Instant placedTo,
    String orderNumber,
    Instant afterPlacedAt,
    UUID afterId) {

  /** Copies the locations; an empty set would match nothing, so it holds a placeholder id. */
  public OrderSearch {
    Objects.requireNonNull(locationIds, "locationIds");
    statuses = Set.copyOf(statuses);
    locationIds = locationIds.isEmpty() ? Set.of(new UUID(0, 0)) : Set.copyOf(locationIds);
  }
}
