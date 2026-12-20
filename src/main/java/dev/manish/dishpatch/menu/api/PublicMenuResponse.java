package dev.manish.dishpatch.menu.api;

import dev.manish.dishpatch.menu.application.PublicMenus;
import dev.manish.dishpatch.menu.domain.Availability;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A location's menu as customers see it (KAN-86).
 *
 * @param locationId the location
 * @param categories the categories in order, each with its items
 */
public record PublicMenuResponse(UUID locationId, List<PublicMenuCategory> categories) {

  static PublicMenuResponse of(UUID locationId, PublicMenus.Menu menu) {
    return new PublicMenuResponse(
        locationId, menu.categories().stream().map(PublicMenuCategory::of).toList());
  }

  /**
   * A category.
   *
   * @param id the category
   * @param name its name
   * @param description its description; absent for none
   * @param items its items, in order
   */
  public record PublicMenuCategory(
      UUID id, String name, String description, List<PublicMenuItem> items) {

    static PublicMenuCategory of(PublicMenus.Category category) {
      return new PublicMenuCategory(
          category.id(),
          category.name(),
          category.description().orElse(null),
          category.items().stream().map(PublicMenuItem::of).toList());
    }
  }

  /**
   * An item at the location.
   *
   * @param id the item
   * @param name its name
   * @param description its description; absent for none
   * @param price its price at the location
   * @param tags its tags
   * @param imageUrl its picture; absent for none
   * @param availability whether it can be ordered now
   * @param soldOutUntil when a sold-out item comes back; absent when not set
   * @param modifierGroups its groups of choices, in order
   */
  public record PublicMenuItem(
      UUID id,
      String name,
      String description,
      BigDecimal price,
      List<String> tags,
      String imageUrl,
      Availability availability,
      Instant soldOutUntil,
      List<PublicMenuGroup> modifierGroups) {

    static PublicMenuItem of(PublicMenus.Item item) {
      return new PublicMenuItem(
          item.id(),
          item.name(),
          item.description().orElse(null),
          item.price(),
          item.tags(),
          item.imageUrl().orElse(null),
          item.availability(),
          item.soldOutUntil().orElse(null),
          item.modifierGroups().stream().map(PublicMenuGroup::of).toList());
    }
  }

  /**
   * A group of choices.
   *
   * @param id the group
   * @param name its name
   * @param minChoices the fewest choices to make
   * @param maxChoices the most; absent for no limit
   * @param choices its choices, in order
   */
  public record PublicMenuGroup(
      UUID id, String name, int minChoices, Integer maxChoices, List<PublicMenuChoice> choices) {

    static PublicMenuGroup of(PublicMenus.Group group) {
      return new PublicMenuGroup(
          group.id(),
          group.name(),
          group.minChoices(),
          group.maxChoices().orElse(null),
          group.choices().stream()
              .map(choice ->
                  new PublicMenuChoice(
                      choice.id(), choice.name(), choice.priceDelta(), choice.available()))
              .toList());
    }
  }

  /**
   * One choice.
   *
   * @param id the choice
   * @param name its name
   * @param priceDelta what it adds to the unit price
   * @param available whether it can be chosen now
   */
  public record PublicMenuChoice(UUID id, String name, BigDecimal priceDelta, boolean available) {}
}
