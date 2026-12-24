package dev.manish.dishpatch.order;

import java.time.Instant;
import java.util.UUID;

/**
 * Published inside the transaction that moved an order for a later time to another time (KAN-301).
 * Listeners that email the customer or move the kitchen ticket schedule their work as tasks in the
 * same transaction (ADR 0013), so a rolled-back change triggers nothing.
 *
 * @param orderId the order
 * @param locationId the order's location
 * @param requestedTime the new time
 */
public record OrderTimeChanged(UUID orderId, UUID locationId, Instant requestedTime) {}
