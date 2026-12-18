package dev.manish.architecturefixtures.unboundedfilter.menu.infrastructure;

import java.util.List;
import org.springframework.data.repository.Repository;

/** A query filtered by a list of values, which can still match every row. */
public interface MenuItemRepository extends Repository<Object, Long> {
  List<Object> findByStatusIn(List<String> statuses);
}
