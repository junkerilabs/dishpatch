package dev.manish.architecturefixtures.nativequery.menu.infrastructure;

import org.springframework.data.jpa.repository.Query;

public interface MenuSectionQueries {

  @Query(value = "select count(*) from menu_sections", nativeQuery = true)
  long sections();
}
