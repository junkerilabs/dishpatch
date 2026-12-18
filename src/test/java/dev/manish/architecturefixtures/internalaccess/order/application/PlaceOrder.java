package dev.manish.architecturefixtures.internalaccess.order.application;

import dev.manish.architecturefixtures.internalaccess.menu.domain.MenuItem;

public class PlaceOrder {
  public String itemId(MenuItem item) {
    return item.id();
  }
}
