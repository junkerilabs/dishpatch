package dev.manish.architecturefixtures.datasource.menu.infrastructure;

import java.sql.SQLException;
import javax.sql.DataSource;

public class MenuCounts {

  private final DataSource dataSource;

  public MenuCounts(DataSource dataSource) {
    this.dataSource = dataSource;
  }

  public boolean sections() throws SQLException {
    try (var connection = dataSource.getConnection();
        var statement = connection.createStatement()) {
      return statement.execute("select count(*) from menu_sections");
    }
  }
}
