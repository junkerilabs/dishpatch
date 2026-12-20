package dev.manish.dishpatch.menu.infrastructure;

import dev.manish.dishpatch.menu.domain.Availability;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.math.BigDecimal;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Reads one location's public menu in a fixed number of statements, whatever its size (KAN-86): the
 * revisions, then categories, items, the groups each item offers, and their choices. A location's
 * menu is the brand-wide menu plus its own, with its price and availability overrides applied.
 */
@Component
public class PublicMenuQueries {

  private static final String REVISIONS =
      """
      SELECT coalesce(max(revision) FILTER (WHERE location_id IS NULL), 0) AS brand,
             coalesce(max(revision) FILTER (WHERE location_id = :locationId), 0) AS own
        FROM menu_revisions
       WHERE tenant_id = :tenantId AND (location_id IS NULL OR location_id = :locationId)
      """;

  private static final String CATEGORIES =
      """
      SELECT id, name, description
        FROM menu_categories
       WHERE tenant_id = :tenantId AND archived_at IS NULL
         AND (location_id IS NULL OR location_id = :locationId)
       ORDER BY location_id IS NOT NULL, sort_order, name, id
      """;

  private static final String ITEMS =
      """
      SELECT i.id, i.category_id, i.name, i.description, coalesce(o.price, i.price) AS price,
             i.tags, i.image_url, coalesce(o.availability, i.availability) AS availability,
             CASE WHEN o.availability IS NULL THEN i.sold_out_until ELSE o.sold_out_until END
               AS sold_out_until
        FROM menu_items i
        LEFT JOIN menu_item_location_overrides o
          ON o.tenant_id = i.tenant_id AND o.item_id = i.id AND o.location_id = :locationId
       WHERE i.tenant_id = :tenantId AND i.archived_at IS NULL
         AND (i.location_id IS NULL OR i.location_id = :locationId)
      """;

  private static final String SEARCH =
      """
         AND (to_tsvector('simple', i.name) @@ to_tsquery('simple', :words)
              OR i.tags @> ARRAY[:tag]::text[])
      """;

  private static final String ITEM_ORDER = " ORDER BY i.sort_order, i.name, i.id";

  private static final String GROUPS =
      """
      SELECT l.item_id, g.id, g.name, g.min_choices, g.max_choices
        FROM menu_item_modifier_groups l
        JOIN menu_modifier_groups g ON g.tenant_id = l.tenant_id AND g.id = l.group_id
        JOIN menu_items i ON i.tenant_id = l.tenant_id AND i.id = l.item_id
       WHERE l.tenant_id = :tenantId AND g.archived_at IS NULL AND i.archived_at IS NULL
         AND (i.location_id IS NULL OR i.location_id = :locationId)
         AND (g.location_id IS NULL OR g.location_id = :locationId)
       ORDER BY l.item_id, l.sort_order
      """;

  private static final String CHOICES =
      """
      SELECT c.group_id, c.id, c.name, c.price_delta, coalesce(cl.available, c.available) AS available
        FROM menu_modifier_choices c
        JOIN menu_modifier_groups g ON g.tenant_id = c.tenant_id AND g.id = c.group_id
        LEFT JOIN menu_modifier_choice_locations cl
          ON cl.tenant_id = c.tenant_id AND cl.choice_id = c.id AND cl.location_id = :locationId
       WHERE c.tenant_id = :tenantId AND c.archived_at IS NULL AND g.archived_at IS NULL
         AND (g.location_id IS NULL OR g.location_id = :locationId)
       ORDER BY c.group_id, c.sort_order
      """;

  private static final String LOCATION = "locationId";

  private final TenantJdbc jdbc;

  /**
   * Creates the queries.
   *
   * @param jdbc runs them for the current tenant
   */
  public PublicMenuQueries(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The brand-wide and location revision counters, 0 before the first change.
   *
   * @param locationId the location
   * @return the two revisions
   */
  public Revisions revisions(UUID locationId) {
    return jdbc.sql(REVISIONS)
        .param(LOCATION, locationId)
        .query((rs, row) -> new Revisions(rs.getLong("brand"), rs.getLong("own")))
        .single();
  }

  /**
   * The location's categories: the brand-wide ones first, each part in its order.
   *
   * @param locationId the location
   * @return the categories
   */
  public List<CategoryRow> categories(UUID locationId) {
    return jdbc.sql(CATEGORIES)
        .param(LOCATION, locationId)
        .query((rs, row) ->
            new CategoryRow(
                rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("description")))
        .list();
  }

  /**
   * The location's items with its overrides applied, optionally only those matching a search.
   *
   * @param locationId the location
   * @param search the words to find in names, or a tag; empty for every item
   * @return the items, hidden ones included
   */
  public List<ItemRow> items(UUID locationId, Optional<Search> search) {
    var statement =
        jdbc.sql(ITEMS + (search.isPresent() ? SEARCH : "") + ITEM_ORDER)
            .param(LOCATION, locationId);
    if (search.isPresent()) {
      statement = statement.param("words", search.get().words()).param("tag", search.get().tag());
    }
    return statement.query(PublicMenuQueries::item).list();
  }

  /**
   * The modifier groups each of the location's items offers, in the item's order.
   *
   * @param locationId the location
   * @return one row per item and group
   */
  public List<GroupRow> groups(UUID locationId) {
    return jdbc.sql(GROUPS)
        .param(LOCATION, locationId)
        .query((rs, row) ->
            new GroupRow(
                rs.getObject("item_id", UUID.class),
                rs.getObject("id", UUID.class),
                rs.getString("name"),
                rs.getInt("min_choices"),
                (Integer) rs.getObject("max_choices")))
        .list();
  }

  /**
   * The choices of the groups the location offers, with its availability overrides applied.
   *
   * @param locationId the location
   * @return the choices, unavailable ones included
   */
  public List<ChoiceRow> choices(UUID locationId) {
    return jdbc.sql(CHOICES)
        .param(LOCATION, locationId)
        .query((rs, row) ->
            new ChoiceRow(
                rs.getObject("group_id", UUID.class),
                rs.getObject("id", UUID.class),
                rs.getString("name"),
                rs.getBigDecimal("price_delta"),
                rs.getBoolean("available")))
        .list();
  }

  private static ItemRow item(ResultSet rs, int row) throws SQLException {
    Array tags = rs.getArray("tags");
    Timestamp soldOutUntil = rs.getTimestamp("sold_out_until");
    return new ItemRow(
        rs.getObject("id", UUID.class),
        rs.getObject("category_id", UUID.class),
        rs.getString("name"),
        rs.getString("description"),
        rs.getBigDecimal("price"),
        tags == null ? List.of() : Arrays.asList((String[]) tags.getArray()),
        rs.getString("image_url"),
        Availability.valueOf(rs.getString("availability")),
        soldOutUntil == null ? null : soldOutUntil.toInstant());
  }

  /**
   * What a search looks for.
   *
   * @param words a full-text query on the simple configuration, each word a prefix
   * @param tag a tag to match exactly
   */
  public record Search(String words, String tag) {}

  /**
   * The menu's revision counters.
   *
   * @param brand the brand-wide menu's
   * @param location the location's own
   */
  public record Revisions(long brand, long location) {}

  /**
   * A category row.
   *
   * @param id the category
   * @param name its name
   * @param description its description, or null
   */
  public record CategoryRow(UUID id, String name, String description) {}

  /**
   * An item row, overrides applied.
   *
   * @param id the item
   * @param categoryId its category
   * @param name its name
   * @param description its description, or null
   * @param price its price at the location
   * @param tags its tags
   * @param imageUrl its picture, or null
   * @param availability its stored availability at the location
   * @param soldOutUntil when it comes back if sold out, or null
   */
  public record ItemRow(
      UUID id,
      UUID categoryId,
      String name,
      String description,
      BigDecimal price,
      List<String> tags,
      String imageUrl,
      Availability availability,
      Instant soldOutUntil) {}

  /**
   * A group one item offers.
   *
   * @param itemId the item
   * @param id the group
   * @param name its name
   * @param minChoices the fewest choices to make
   * @param maxChoices the most, or null for no limit
   */
  public record GroupRow(UUID itemId, UUID id, String name, int minChoices, Integer maxChoices) {}

  /**
   * A choice of a group.
   *
   * @param groupId the group
   * @param id the choice
   * @param name its name
   * @param priceDelta what it adds to the unit price
   * @param available whether it can be chosen at the location
   */
  public record ChoiceRow(
      UUID groupId, UUID id, String name, BigDecimal priceDelta, boolean available) {}
}
