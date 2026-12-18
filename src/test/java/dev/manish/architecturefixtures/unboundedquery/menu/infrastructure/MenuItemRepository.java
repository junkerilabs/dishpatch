package dev.manish.architecturefixtures.unboundedquery.menu.infrastructure;

import java.util.List;
import org.springframework.data.domain.Sort;
import org.springframework.data.repository.Repository;

/** A derived query sorted but not limited. */
public interface MenuItemRepository extends Repository<Object, Long> {
  List<Object> findByMenuId(String menuId, Sort sort);
}
