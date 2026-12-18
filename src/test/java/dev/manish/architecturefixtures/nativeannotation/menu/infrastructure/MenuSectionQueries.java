package dev.manish.architecturefixtures.nativeannotation.menu.infrastructure;

import org.springframework.data.jpa.repository.NativeQuery;

public interface MenuSectionQueries {

  @NativeQuery("select count(*) from menu_sections")
  long sections();
}
