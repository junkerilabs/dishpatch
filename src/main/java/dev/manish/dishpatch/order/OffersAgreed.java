package dev.manish.dishpatch.order;

import java.util.UUID;

/**
 * A guest or customer ticked at checkout that they want the restaurant's offers by email (KAN-514).
 * Published in the transaction that places the order, once however often the request is repeated.
 *
 * @param orderId the order they placed
 */
public record OffersAgreed(UUID orderId) {}
