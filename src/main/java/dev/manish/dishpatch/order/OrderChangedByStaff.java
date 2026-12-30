package dev.manish.dishpatch.order;

import java.util.UUID;

/**
 * Published inside the transaction in which staff changed an order they took, before it was paid.
 *
 * @param orderId the order
 * @param locationId the location that makes it
 * @param staffId who changed it
 * @param forKitchen whether the kitchen has something else to make, or another note to read
 * @param timeChanged whether the order is for another time
 */
public record OrderChangedByStaff(
    UUID orderId, UUID locationId, UUID staffId, boolean forKitchen, boolean timeChanged) {}
