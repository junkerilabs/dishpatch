package dev.manish.architecturefixtures.valid.menu.infrastructure;

import dev.manish.architecturefixtures.valid.menu.domain.MenuItem;

public class MenuItemStore {
  public MenuItem find(String id) {
    return new MenuItem(id, "Soup");
  }
}
