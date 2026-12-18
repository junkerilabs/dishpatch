package dev.manish.architecturefixtures.unboundedstore.menu.infrastructure;

import java.util.List;
import org.springframework.stereotype.Repository;

/** A hand-written repository that returns every row. */
@Repository
public class MenuItemStore {
  public List<String> names() {
    return List.of();
  }
}
