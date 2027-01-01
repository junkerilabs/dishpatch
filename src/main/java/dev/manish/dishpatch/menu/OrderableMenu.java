package dev.manish.dishpatch.menu;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What a customer can put in a cart at a location (KAN-95): the items the storefront shows there
 * now, with the location's prices and availability. Hidden and archived items, and items in
 * archived categories, are left out. Read in the current tenant.
 */
public interface OrderableMenu {

  /**
   * The items customers can see at a location now, by id. It reads the same cached menu the
   * storefront shows, so a cart is held to exactly what the customer saw, in a fixed number of
   * statements whatever the cart's size.
   *
   * @param locationId the location, which the caller has already checked exists
   * @return the items
   */
  Map<UUID, Item> items(UUID locationId);

  /**
   * The items staff can sell at a location now, by id (KAN-367): those customers see, and those the
   * location hides from the website.
   *
   * @param locationId the location, which the caller has already checked exists
   * @return the items
   */
  Map<UUID, Item> staffItems(UUID locationId);

  /**
   * The items customers can order for catering at a location now, by id (KAN-304), read the same
   * way from the catering menu.
   *
   * @param locationId the location, which the caller has already checked takes catering orders
   * @return the items
   */
  Map<UUID, Item> cateringItems(UUID locationId);

  /**
   * An item customers can see.
   *
   * @param id the item
   * @param categoryId the category it is in, which coupons can target
   * @param name its name
   * @param price its price at the location
   * @param available whether it can be ordered now; false while sold out
   * @param groups the groups of choices it offers, in order
   * @param minQuantity the fewest one catering order takes, or {@code null} for no limit
   * @param maxQuantity the most one catering order takes, or {@code null} for no limit
   */
  record Item(
      UUID id,
      UUID categoryId,
      String name,
      BigDecimal price,
      boolean available,
      List<Group> groups,
      Integer minQuantity,
      Integer maxQuantity) {

    /** Copies the groups. */
    public Item {
      groups = List.copyOf(groups);
    }
  }

  /**
   * A group of choices an item offers.
   *
   * @param id the group
   * @param name its name, such as "Size"
   * @param minChoices the fewest choices to make
   * @param maxChoices the most, or {@code null} for no limit
   * @param repeatable whether a choice may be made more than once, each time counted
   * @param choices its choices, in order
   */
  record Group(
      UUID id,
      String name,
      int minChoices,
      Integer maxChoices,
      boolean repeatable,
      List<Choice> choices) {

    /** Copies the choices. */
    public Group {
      choices = List.copyOf(choices);
    }
  }

  /**
   * One choice.
   *
   * @param id the choice
   * @param name its name
   * @param priceDelta what it adds to the unit price
   * @param available whether it can be chosen at the location now
   */
  record Choice(UUID id, String name, BigDecimal priceDelta, boolean available) {}
}
