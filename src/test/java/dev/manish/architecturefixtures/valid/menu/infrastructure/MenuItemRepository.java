package dev.manish.architecturefixtures.valid.menu.infrastructure;

import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.Window;
import org.springframework.data.repository.Repository;

/** Every collection-returning query is bounded by a parameter or explains its cap. */
public interface MenuItemRepository extends Repository<Object, Long> {
  Optional<Object> findById(Long id);

  List<Object> findByMenuId(String menuId, Limit limit);

  Slice<Object> findByCategory(String category, Pageable pageable);

  Window<Object> findByStatus(String status, ScrollPosition position, Limit limit);

  @BoundedResult("callers pass at most 100 ids")
  List<Object> findAllByIdIn(List<Long> ids);

  @BoundedResult("at most seven rows, one per weekday")
  List<Object> findOpeningHours(String locationId);
}
