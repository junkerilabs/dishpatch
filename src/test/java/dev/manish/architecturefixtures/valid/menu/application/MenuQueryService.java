package dev.manish.architecturefixtures.valid.menu.application;

import dev.manish.architecturefixtures.valid.menu.MenuCatalog;
import dev.manish.architecturefixtures.valid.menu.infrastructure.MenuItemStore;
import org.springframework.transaction.annotation.Transactional;

public class MenuQueryService implements MenuCatalog {
  private final MenuItemStore store;

  public MenuQueryService(MenuItemStore store) {
    this.store = store;
  }

  @Override
  @Transactional(readOnly = true)
  public String nameOf(String itemId) {
    return store.find(itemId).name();
  }
}
