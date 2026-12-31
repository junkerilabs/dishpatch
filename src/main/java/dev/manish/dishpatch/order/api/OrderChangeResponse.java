package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.application.OrderChange;
import dev.manish.dishpatch.pricing.OrderChannel;
import java.time.Instant;
import java.util.UUID;

/**
 * The data of an {@code order-changed} event (KAN-107). It names the order and what changed; read
 * the order again for the rest.
 *
 * @param orderId the order
 * @param locationId the location that makes it
 * @param change what changed
 * @param status the order's status after the change, when the change says it
 * @param channel where the order was placed, for a new order and one the client missed
 * @param deliveryStatus where the delivery stands, for a delivery change
 * @param awaitsPayment true for a new or missed order whose card payment has not arrived; absent
 *     otherwise
 * @param changedAt when it changed
 */
public record OrderChangeResponse(
    UUID orderId,
    UUID locationId,
    OrderChange.Type change,
    OrderStatus status,
    OrderChannel channel,
    String deliveryStatus,
    Boolean awaitsPayment,
    Instant changedAt) {

  /**
   * The change as the client gets it.
   *
   * @param change the change
   * @return the event data
   */
  static OrderChangeResponse of(OrderChange change) {
    return new OrderChangeResponse(
        change.orderId(),
        change.locationId(),
        change.type(),
        change.status().orElse(null),
        change.channel().orElse(null),
        change.deliveryStatus().orElse(null),
        change.awaitsPayment() ? change.awaitsPayment() : null,
        change.at());
  }
}
