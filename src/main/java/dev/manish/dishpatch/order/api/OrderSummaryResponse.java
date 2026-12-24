package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.order.application.OrderQueries.Summary;
import dev.manish.dishpatch.pricing.Fulfillment;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One order in a list (KAN-97).
 *
 * @param id the order
 * @param locationId its location
 * @param orderNumber the number staff and the customer see
 * @param status where it stands
 * @param fulfillment pickup or delivery
 * @param payment where its payment stands
 * @param total what the customer pays
 * @param currency the ISO 4217 code of the amounts
 * @param guestName the guest's name; absent for a signed-in customer
 * @param placedAt when it was placed
 * @param requestedTime the later time the customer asked for; absent for as soon as possible
 * @param kitchenAt when the kitchen starts an order for a later time; absent otherwise
 * @param catering whether it is a catering order
 * @param lines what was ordered, as on one order
 * @param specialInstructions the customer's note for the order; empty for none
 */
public record OrderSummaryResponse(
    UUID id,
    UUID locationId,
    String orderNumber,
    OrderStatus status,
    Fulfillment fulfillment,
    OrderView.Payment payment,
    BigDecimal total,
    String currency,
    String guestName,
    Instant placedAt,
    Instant requestedTime,
    Instant kitchenAt,
    boolean catering,
    List<OrderResponse.OrderItem> lines,
    String specialInstructions) {

  static OrderSummaryResponse of(Summary order) {
    return new OrderSummaryResponse(
        order.id(),
        order.locationId(),
        order.orderNumber(),
        order.status(),
        order.fulfillment(),
        order.payment(),
        order.total().amount(),
        order.total().currency().getCurrencyCode(),
        order.guestName().orElse(null),
        order.placedAt(),
        order.requestedTime().orElse(null),
        order.kitchenAt().orElse(null),
        order.catering(),
        order.lines().stream().map(OrderResponse.OrderItem::of).toList(),
        order.specialInstructions());
  }
}
