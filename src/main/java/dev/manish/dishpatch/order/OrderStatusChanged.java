package dev.manish.dishpatch.order;

import java.time.Instant;
import java.util.UUID;

/**
 * Published inside the transaction that changed an order's status, after the status history row is
 * written. Listeners that send emails, print or push live updates schedule their work as tasks in
 * the same transaction (ADR 0013), so a rolled-back change triggers nothing.
 *
 * @param orderId the order
 * @param locationId the order's location
 * @param from the status before
 * @param to the status after
 * @param changedAt when it changed
 * @param undone whether staff took the order's last move back, so that {@code to} is where it was
 *     before. Nothing that the status starts, such as an email or a ticket, is due again
 * @param again whether the order was at this status before, as when the kitchen brought its ticket
 *     back and made it ready once more. The customer heard of it the first time
 */
public record OrderStatusChanged(
    UUID orderId,
    UUID locationId,
    OrderStatus from,
    OrderStatus to,
    Instant changedAt,
    boolean undone,
    boolean again) {

  /**
   * A move onward, to a status the order never had.
   *
   * @param orderId the order
   * @param locationId the order's location
   * @param from the status before
   * @param to the status after
   * @param changedAt when it changed
   */
  public OrderStatusChanged(
      UUID orderId, UUID locationId, OrderStatus from, OrderStatus to, Instant changedAt) {
    this(orderId, locationId, from, to, changedAt, false, false);
  }
}
