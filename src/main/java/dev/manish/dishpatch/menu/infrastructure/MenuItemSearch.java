package dev.manish.dishpatch.menu.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Finds a location's active items by the words of their names and tags, through the full-text index
 * from migration V413. Each word the customer typed matches the start of a word, so "chick" finds
 * "Chicken tikka". The words are taken from the text here, as letters and digits only, and the
 * query goes in as one bound value; ranking matches needs PostgreSQL's full-text search, which no
 * portable SQL offers, so that part stays specific to it.
 */
@Component
public class MenuItemSearch {

  private static final String SEARCH =
      """
      SELECT i.id
        FROM menu_items i
       WHERE i.tenant_id = :tenantId
         AND (i.location_id IS NULL OR i.location_id = :locationId)
         AND i.archived_at IS NULL
         AND i.search_document @@ to_tsquery('simple', :query)
       ORDER BY ts_rank(i.search_document, to_tsquery('simple', :query)) DESC, i.name, i.id
       FETCH FIRST (:limit) ROWS ONLY
      """;

  /** Anything that is not a letter or a digit separates words. */
  private static final Pattern NOT_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");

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
    return prefixQuery(text)
        .map(query ->
            jdbc.sql(SEARCH)
                .param("locationId", locationId)
                .param("query", query)
                .param("limit", limit)
                .query(UUID.class)
                .list())
        .orElse(List.of());
  }

  /**
   * The full-text query that matches the start of every word in the text.
   *
   * @param text what the customer typed
   * @return such as {@code chick:* & tikka:*}, or empty when the text holds no words
   */
  static Optional<String> prefixQuery(String text) {
    String query =
        NOT_WORD
            .splitAsStream(text.toLowerCase(Locale.ROOT))
            .filter(word -> !word.isEmpty())
            .map("%s:*"::formatted)
            .collect(Collectors.joining(" & "));
    return query.isEmpty() ? Optional.empty() : Optional.of(query);
  }
}
