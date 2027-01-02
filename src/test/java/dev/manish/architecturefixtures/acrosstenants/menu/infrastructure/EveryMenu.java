package dev.manish.architecturefixtures.acrosstenants.menu.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;

public class EveryMenu {

  private final TenantJdbc jdbc;

  public EveryMenu(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  public long sections() {
    return jdbc.acrossTenants("select count(*) from menu_sections").query(Long.class).single();
  }
}
