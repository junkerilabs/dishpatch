package dev.manish.dishpatch.platform.domain;

import java.util.UUID;

/**
 * Which restaurants the console lists (KAN-320). Every part is optional.
 *
 * @param status only this status, or {@code null}
 * @param text text in the name, slug or a domain, or {@code null}
 * @param planId only restaurants with an open location on this plan, or {@code null}
 */
public record RestaurantFilter(TenantStatus status, String text, UUID planId) {}
