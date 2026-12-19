package dev.manish.architecturefixtures.rawsql.menu.infrastructure;

import org.springframework.jdbc.core.simple.JdbcClient;

public class MenuCounts {

  private final JdbcClient jdbc;

  public MenuCounts(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public long sections() {
    return jdbc.sql("select count(*) from menu_sections").query(Long.class).single();
  }
}
