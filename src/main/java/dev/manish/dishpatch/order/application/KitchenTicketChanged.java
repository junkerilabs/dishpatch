package dev.manish.dishpatch.order.application;

import java.util.UUID;

/**
 * Published inside the transaction that changed what the kitchen did with an order (KAN-370).
 *
 * @param orderId the order
 * @param locationId its location
 */
record KitchenTicketChanged(UUID orderId, UUID locationId) {}
