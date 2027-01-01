package dev.manish.dishpatch.menu.application;

import dev.manish.dishpatch.menu.OrderableMenu;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Answers the cart checks from the cached public menu, so checkout and storefront agree. */
@Service
class OrderableMenuReader implements OrderableMenu {

  private final PublicMenus menus;

  /**
   * Creates the reader.
   *
   * @param menus the public menu, cached per location
   */
  OrderableMenuReader(PublicMenus menus) {
    this.menus = menus;
  }

  @Override
  public Map<UUID, Item> items(UUID locationId) {
    return byId(menus.read(locationId).menu());
  }

  @Override
  public Map<UUID, Item> staffItems(UUID locationId) {
    return byId(menus.readForStaff(locationId).menu());
  }

  @Override
  public Map<UUID, Item> cateringItems(UUID locationId) {
    return byId(menus.readCatering(locationId).menu());
  }

  private static Map<UUID, Item> byId(PublicMenu menu) {
    Map<UUID, Group> groups = new LinkedHashMap<>();
    for (PublicMenu.PublicModifierGroup group : menu.modifierGroups()) {
      groups.put(
          group.id(),
          new Group(
              group.id(),
              group.name(),
              group.minChoices(),
              group.maxChoices(),
              group.repeatable(),
              group.choices().stream()
                  .map(choice ->
                      new Choice(
                          choice.id(), choice.name(), choice.priceDelta(), choice.available()))
                  .toList()));
    }
    Map<UUID, Item> items = new LinkedHashMap<>();
    for (PublicMenu.PublicCategory category : menu.categories()) {
      for (PublicMenu.PublicItem item : category.items()) {
        items.put(
            item.id(),
            new Item(
                item.id(),
                category.id(),
                item.name(),
                item.price(),
                item.available(),
                item.modifierGroupIds().stream().map(groups::get).toList(),
                item.minQuantity(),
                item.maxQuantity()));
      }
    }
    return Map.copyOf(items);
  }
}
