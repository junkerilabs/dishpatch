package dev.manish.dishpatch.order.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * An order that the kitchen lacks, where a program brings it the orders (KAN-462).
 *
 * @param orderId the order
 * @param orderNumber its number
 * @param placedAt when it was placed
 */
public record MissingInKitchen(UUID orderId, String orderNumber, Instant placedAt) {}
