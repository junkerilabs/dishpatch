package dev.manish.dishpatch.order;

import java.util.UUID;

/**
 * Published inside the transaction that recorded an order paid at a till (KAN-375). Unlike {@link
 * OrderPaid}, it sends nobody an email: the guest is standing there.
 *
 * @param orderId the order
 * @param locationId the location that makes it
 */
public record OrderPaidAtTill(UUID orderId, UUID locationId) {}
