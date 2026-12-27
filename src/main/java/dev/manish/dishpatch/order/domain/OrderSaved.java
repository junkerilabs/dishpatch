package dev.manish.dishpatch.order.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * Published inside the module each time an order is saved, in the same transaction, so the sales
 * summary of its day can follow (KAN-186).
 *
 * @param locationId the order's location
 * @param placedAt when it was placed
 */
public record OrderSaved(UUID locationId, Instant placedAt) {}
