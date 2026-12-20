package dev.manish.dishpatch.order;

import java.time.Instant;
import java.util.UUID;

/**
 * Published inside the transaction that wrote a new order, after its lines and first status history
 * entry. Listeners that print the kitchen ticket, send the confirmation or push a live update
 * schedule their work as tasks in the same transaction (ADR 0013), so a rolled-back order triggers
 * nothing. Read the order with {@link OrderLookup}.
 *
 * @param orderId the order
 * @param locationId the location that makes it
 * @param placedAt when it was placed
 */
public record OrderPlaced(UUID orderId, UUID locationId, Instant placedAt) {}
