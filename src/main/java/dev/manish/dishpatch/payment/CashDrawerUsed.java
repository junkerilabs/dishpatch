package dev.manish.dishpatch.payment;

import java.util.UUID;

/**
 * Published inside the transaction that puts cash in a till's drawer, takes it out or opens it for
 * no sale (KAN-377), so a printer the drawer is plugged into can open it.
 *
 * @param locationId the till's location
 * @param deviceId the till
 */
public record CashDrawerUsed(UUID locationId, UUID deviceId) {}
