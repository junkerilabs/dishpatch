package dev.manish.dishpatch.menu.application;

import dev.manish.dishpatch.shared.error.DomainException;

/**
 * How large one part of a menu may grow (KAN-267). A location's public menu is its own part plus
 * the brand-wide part, so capping each part bounds every public menu on the shared instance. Only
 * rows that are not archived count: archiving frees a place. Callers check under the menu lock
 * ({@link MenuAccess#lock}), so concurrent creates cannot both pass the cap.
 */
final class MenuLimits {

  /** The most active categories in one part of a menu. */
  static final int MAX_CATEGORIES = 200;

  /** The most active items in one part of a menu. */
  static final int MAX_ITEMS = 2_000;

  /** The most active modifier groups in one part of a menu. */
  static final int MAX_MODIFIER_GROUPS = 500;

  private MenuLimits() {}

  /** Refuses another category when the part already holds the most it may. */
  static void requireCategoryRoom(long activeCategories) {
    requireRoom(activeCategories, MAX_CATEGORIES, "categories");
  }

  /** Refuses another item when the part already holds the most it may. */
  static void requireItemRoom(long activeItems) {
    requireRoom(activeItems, MAX_ITEMS, "items");
  }

  /** Refuses another modifier group when the part already holds the most it may. */
  static void requireModifierGroupRoom(long activeGroups) {
    requireRoom(activeGroups, MAX_MODIFIER_GROUPS, "modifier groups");
  }

  private static void requireRoom(long active, int max, String what) {
    if (active >= max) {
      throw new DomainException(
          MenuErrorCode.MENU_LIMIT_REACHED,
          "This menu already has %d %s, the most it may; archive one first.".formatted(max, what));
    }
  }
}
