package dev.manish.architecturefixtures.unboundedcrud.menu.infrastructure;

import org.springframework.data.repository.ListCrudRepository;

/** Inherits findAll(), which reads the whole table. */
public interface MenuItemRepository extends ListCrudRepository<Object, Long> {}
