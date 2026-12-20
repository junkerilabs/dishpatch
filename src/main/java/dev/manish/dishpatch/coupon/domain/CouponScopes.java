package dev.manish.dishpatch.coupon.domain;

import java.util.Set;
import java.util.UUID;

/**
 * Who and what a coupon is limited to. An empty set leaves the coupon open for that kind.
 *
 * @param locations the locations it is valid at
 * @param customers the customers it is for
 * @param items the menu items its discount applies to
 * @param categories the menu categories whose items its discount applies to
 */
public record CouponScopes(
    Set<UUID> locations, Set<UUID> customers, Set<UUID> items, Set<UUID> categories) {

  /** A coupon with no limits. */
  public static final CouponScopes OPEN = new CouponScopes(Set.of(), Set.of(), Set.of(), Set.of());

  /** Copies the sets. */
  public CouponScopes {
    locations = Set.copyOf(locations);
    customers = Set.copyOf(customers);
    items = Set.copyOf(items);
    categories = Set.copyOf(categories);
  }

  /**
   * Whether the discount applies to only some items.
   *
   * @return true when items or categories are listed
   */
  boolean limitsItems() {
    return !items.isEmpty() || !categories.isEmpty();
  }
}
