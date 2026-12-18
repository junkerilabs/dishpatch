package dev.manish.architecturefixtures.valid.order.application;

import dev.manish.architecturefixtures.valid.menu.MenuCatalog;
import dev.manish.architecturefixtures.valid.shared.Money;

public class OrderPlacementService {
  private final MenuCatalog menu;

  public OrderPlacementService(MenuCatalog menu) {
    this.menu = menu;
  }

  public String describe(String itemId, Money price) {
    return menu.nameOf(itemId) + " " + price.amount();
  }
}
