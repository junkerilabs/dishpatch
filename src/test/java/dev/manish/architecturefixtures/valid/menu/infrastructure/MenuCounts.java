package dev.manish.architecturefixtures.valid.menu.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;

public class MenuCounts {

  private final TenantJdbc jdbc;

  public MenuCounts(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  public long sections() {
    return jdbc.sql("select count(*) from menu_sections where tenant_id = :tenantId")
        .query(Long.class)
        .single();
  }
}
