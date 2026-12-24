package dev.manish.dishpatch.location.domain;

import java.util.UUID;

/**
 * What an operator sees of a location's business (KAN-320).
 *
 * @param locationId the location
 * @param payoutsEnabled whether it can be paid out
 * @param ordersLast30Days its orders in the last 30 days, without cancelled ones and online ones
 *     that were never paid
 */
public record LocationActivity(UUID locationId, boolean payoutsEnabled, long ordersLast30Days) {}
