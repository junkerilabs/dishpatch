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
 */
public record OrderStatusChanged(
    UUID orderId,
    UUID locationId,
    OrderStatus from,
    OrderStatus to,
    Instant changedAt,
    boolean undone) {

  /**
   * A move onward.
   *
   * @param orderId the order
   * @param locationId the order's location
   * @param from the status before
   * @param to the status after
   * @param changedAt when it changed
   */
  public OrderStatusChanged(
      UUID orderId, UUID locationId, OrderStatus from, OrderStatus to, Instant changedAt) {
    this(orderId, locationId, from, to, changedAt, false);
  }
}
