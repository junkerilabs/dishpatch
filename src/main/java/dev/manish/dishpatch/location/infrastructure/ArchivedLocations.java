package dev.manish.dishpatch.location.infrastructure;

import dev.manish.dishpatch.location.domain.ArchivedLocation;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

/**
 * The current tenant's archived locations. Hibernate's soft delete hides them from every JPA query,
 * so they are read and restored with plain SQL (KAN-159).
 */
@Component
public class ArchivedLocations {

  private final TenantJdbc jdbc;

  /**
   * Creates the queries.
   *
   * @param jdbc runs them for the current tenant
   */
  ArchivedLocations(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Pages the archived locations, most recently archived first.
   *
   * @param pageable the page; its sort is ignored
   * @return one page of archived locations
   */
  public Page<ArchivedLocation> list(Pageable pageable) {
    List<ArchivedLocation> rows =
        jdbc.sql(
                """
                SELECT id, slug, name, archived_at
                FROM locations
                WHERE tenant_id = :tenantId AND archived_at IS NOT NULL
                ORDER BY archived_at DESC, id
                OFFSET :offset ROWS FETCH FIRST :limit ROWS ONLY
                """)
            .param("limit", pageable.getPageSize())
            .param("offset", pageable.getOffset())
            .query((row, number) ->
                new ArchivedLocation(
                    row.getObject("id", UUID.class),
                    row.getString("slug"),
                    row.getString("name"),
                    row.getObject("archived_at", OffsetDateTime.class).toInstant()))
            .list();
    long total =
        jdbc.sql(
                """
                SELECT count(*) FROM locations \
                WHERE tenant_id = :tenantId AND archived_at IS NOT NULL\
                """)
            .query(Long.class)
            .single();
    return new PageImpl<>(rows, pageable, total);
  }

  /**
   * Whether an archived location has this id.
   *
   * @param id the location
   * @return false when it is active or unknown
   */
  public boolean contains(UUID id) {
    return jdbc.sql(
            """
            SELECT id FROM locations \
            WHERE tenant_id = :tenantId AND id = :id AND archived_at IS NOT NULL\
            """)
        .param("id", id)
        .query(UUID.class)
        .optional()
        .isPresent();
  }

  /**
   * Brings an archived location back.
   *
   * @param id the location
   * @return whether an archived location with that id was restored
   */
  public boolean restore(UUID id) {
    return jdbc.sql(
                """
                UPDATE locations SET archived_at = NULL \
                WHERE tenant_id = :tenantId AND id = :id AND archived_at IS NOT NULL\
                """)
            .param("id", id)
            .update()
        == 1;
  }
}
