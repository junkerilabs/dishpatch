package dev.manish.dishpatch.menu.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Finds a location's active items by the words of their names and tags, through the full-text index
 * from migration V413. Each word the customer typed matches the start of a word, so "chick" finds
 * "Chicken tikka". PostgreSQL splits and quotes the words itself, so any text is safe to search
 * for.
 */
@Component
public class MenuItemSearch {

  private static final String SEARCH =
      """
      WITH typed AS (
        SELECT to_tsquery('simple', string_agg(quote_literal(lexeme) || ':*', ' & ')) AS query
          FROM unnest(to_tsvector('simple', :text))
      )
      SELECT i.id
        FROM menu_items i, typed
       WHERE i.tenant_id = :tenantId
         AND (i.location_id IS NULL OR i.location_id = :locationId)
         AND i.archived_at IS NULL
         AND i.search_document @@ typed.query
       ORDER BY ts_rank(i.search_document, typed.query) DESC, i.name, i.id
       LIMIT :limit
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the search.
   *
   * @param jdbc runs the query for the current tenant
   */
  public MenuItemSearch(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The best matches among the items a location may show, best first.
   *
   * @param locationId the location
   * @param text what the customer typed
   * @param limit the most matches to return
   * @return the matching item ids; none when the text holds no words
   */
  public List<UUID> matching(UUID locationId, String text, int limit) {
    return jdbc.sql(SEARCH)
        .param("locationId", locationId)
        .param("text", text)
        .param("limit", limit)
        .query(UUID.class)
        .list();
  }
}
