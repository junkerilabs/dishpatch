package dev.manish.dishpatch.order;

import java.util.UUID;

/**
 * Published inside the transaction that recorded money given back on an order, in part or in full.
 *
 * @param orderId the order
 * @param locationId the location that made it
 */
public record OrderRefunded(UUID orderId, UUID locationId) {}
