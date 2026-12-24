package dev.manish.dishpatch.location.api;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import dev.manish.dishpatch.location.application.LocationOverview.ActiveLocation;

/**
 * A location in a restaurant's list as operators see it (KAN-320): everything its staff edit, and
 * whether it is paid and used.
 *
 * @param location the location, its fields side by side with the others here
 * @param payoutsEnabled whether it can be paid out
 * @param ordersLast30Days its orders in the last 30 days, without cancelled ones and online ones
 *     that were never paid
 */
public record TenantLocationResponse(
    @JsonUnwrapped AdminLocationResponse location, boolean payoutsEnabled, long ordersLast30Days) {

  static TenantLocationResponse of(ActiveLocation found) {
    return new TenantLocationResponse(
        AdminLocationResponse.of(found.location()),
        found.activity().payoutsEnabled(),
        found.activity().ordersLast30Days());
  }
}
