package dev.manish.dishpatch.location.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** What every location of the current tenant is called, archived ones too, in one query. */
@Component
public class LocationNameRows {

  private final TenantJdbc jdbc;

  /**
   * Creates the query.
   *
   * @param jdbc runs it for the current tenant
   */
  LocationNameRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Reads the names.
   *
   * @return the locations, by name
   */
  public List<Row> all() {
    return jdbc.sql(
            """
            SELECT id, slug, name, city, time_zone, currency, archived_at
            FROM locations
            WHERE tenant_id = :tenantId
            ORDER BY name, id
            """)
        .query((row, number) ->
            new Row(
                row.getObject("id", UUID.class),
                row.getString("slug"),
                row.getString("name"),
                row.getString("city"),
                ZoneId.of(row.getString("time_zone")),
                Currency.getInstance(row.getString("currency").strip()),
                row.getObject("archived_at") != null))
        .list();
  }

  /**
   * One location.
   *
   * @param id the location
   * @param slug its URL name, which no other has
   * @param name the name customers read
   * @param city where it is
   * @param timeZone its time zone
   * @param currency the currency of its prices
   * @param archived whether it is archived
   */
  public record Row(
      UUID id,
      String slug,
      String name,
      String city,
      ZoneId timeZone,
      Currency currency,
      boolean archived) {}
}
