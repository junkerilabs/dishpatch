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
 */
public record OrderStatusChanged(
    UUID orderId, UUID locationId, OrderStatus from, OrderStatus to, Instant changedAt) {}
