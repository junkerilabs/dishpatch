package dev.manish.dishpatch.menu.application;

import dev.manish.dishpatch.menu.OrderableMenu;
import dev.manish.dishpatch.menu.domain.Availability;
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
    Map<UUID, Item> items = new LinkedHashMap<>();
    for (PublicMenus.Category category : menus.menu(locationId).categories()) {
      for (PublicMenus.Item item : category.items()) {
        items.put(
            item.id(),
            new Item(
                item.id(),
                category.id(),
                item.name(),
                item.price(),
                item.availability() == Availability.AVAILABLE,
                item.modifierGroups().stream()
                    .map(group ->
                        new Group(
                            group.id(),
                            group.name(),
                            group.minChoices(),
                            group.maxChoices().orElse(null),
                            group.choices().stream()
                                .map(choice ->
                                    new Choice(
                                        choice.id(),
                                        choice.name(),
                                        choice.priceDelta(),
                                        choice.available()))
                                .toList()))
                    .toList()));
      }
    }
    return Map.copyOf(items);
  }
}
