package dev.manish.architecturefixtures.transaction.menu.infrastructure;

import org.springframework.transaction.annotation.Transactional;

public class MenuStore {
  @Transactional
  public void save() {
    // Intentionally empty: the annotation is what the rule checks.
  }
}
