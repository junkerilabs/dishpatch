package dev.manish.dishpatch.order;

import java.util.UUID;

/**
 * Published inside the transaction in which staff took something off an order, or took that back
 * (KAN-376), so the order comes to another total.
 *
 * @param orderId the order
 * @param locationId the location that makes it
 */
public record OrderDiscounted(UUID orderId, UUID locationId) {}
