package dev.manish.architecturefixtures.leak.menu;

import dev.manish.architecturefixtures.leak.menu.domain.MenuItem;

public interface MenuCatalog {
  MenuItem find(String id);
}
