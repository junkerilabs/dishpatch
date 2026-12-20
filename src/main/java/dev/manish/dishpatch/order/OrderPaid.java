package dev.manish.dishpatch.order;

import java.util.UUID;

/**
 * Published inside the transaction that recorded an order's online payment, once per order: a
 * repeated report of the same payment publishes nothing. The confirmation email of an order paid by
 * card waits for this (KAN-105).
 *
 * @param orderId the order
 * @param locationId the location that makes it
 */
public record OrderPaid(UUID orderId, UUID locationId) {}
