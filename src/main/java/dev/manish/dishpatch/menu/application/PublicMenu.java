package dev.manish.dishpatch.menu.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A location's menu as the storefront shows it (KAN-86): the location's prices and availability
 * already applied, hidden and archived rows left out. An unchangeable copy, safe to cache and share
 * between requests.
 *
 * @param locationId the location
 * @param categories the categories with at least one item shown, brand-wide ones first, each in
 *     position order
 * @param modifierGroups the modifier groups the items offer, by name; items name them by id, since
 *     a group is often offered with many items
 */
public record PublicMenu(
    UUID locationId, List<PublicCategory> categories, List<PublicModifierGroup> modifierGroups) {

  /** Keeps copies of the lists. */
  public PublicMenu {
    categories = List.copyOf(categories);
    modifierGroups = List.copyOf(modifierGroups);
  }

  /**
   * A category and its items in position order.
   *
   * @param id the category id
   * @param name the name customers read
   * @param description the text under it, or {@code null}
   * @param items the items shown in it
   */
  public record PublicCategory(UUID id, String name, String description, List<PublicItem> items) {

    /** Keeps a copy of the items. */
    public PublicCategory {
      items = List.copyOf(items);
    }
  }

  /**
   * An item at the location's price.
   *
   * @param id the item id
   * @param categoryId the category it shows in
   * @param name the name customers read
   * @param description the text under it, or {@code null}
   * @param price the location's price, or the item's own when the location has none
   * @param tags search tags
   * @param imageUrl its picture, or {@code null}
   * @param available whether it can be ordered now; a sold-out item is shown but not orderable
   * @param soldOutUntil when a sold-out item comes back by itself, or {@code null}
   * @param modifierGroupIds the modifier groups offered with it, in order
   * @param minQuantity on the catering menu, the fewest to order, or {@code null} for one
   * @param maxQuantity on the catering menu, the most to order, or {@code null} for no own limit
   */
  public record PublicItem(
      UUID id,
      UUID categoryId,
      String name,
      String description,
      BigDecimal price,
      List<String> tags,
      String imageUrl,
      boolean available,
      Instant soldOutUntil,
      List<UUID> modifierGroupIds,
      Integer minQuantity,
      Integer maxQuantity) {

    /** Keeps copies of the lists. */
    public PublicItem {
      tags = List.copyOf(tags);
      modifierGroupIds = List.copyOf(modifierGroupIds);
    }
  }

  /**
   * A modifier group and how many of its choices a customer picks.
   *
   * @param id the group id
   * @param name the name customers read
   * @param minChoices the fewest choices to pick
   * @param maxChoices the most choices to pick, or {@code null} for no limit
   * @param repeatable whether a choice may be picked more than once, each time counted
   * @param choices the choices in order
   */
  public record PublicModifierGroup(
      UUID id,
      String name,
      int minChoices,
      Integer maxChoices,
      boolean repeatable,
      List<PublicChoice> choices) {

    /** Keeps a copy of the choices. */
    public PublicModifierGroup {
      choices = List.copyOf(choices);
    }
  }

  /**
   * One choice of a modifier group.
   *
   * @param id the choice id
   * @param name the name customers read
   * @param priceDelta what it adds to the item's price
   * @param available whether customers at the location can pick it now
   */
  public record PublicChoice(UUID id, String name, BigDecimal priceDelta, boolean available) {}
}
