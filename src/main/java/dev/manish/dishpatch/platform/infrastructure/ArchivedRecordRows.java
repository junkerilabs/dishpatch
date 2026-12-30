package dev.manish.dishpatch.platform.infrastructure;

import dev.manish.dishpatch.platform.domain.ArchivedRecord;
import dev.manish.dishpatch.platform.domain.ArchivedRecord.Kind;
import dev.manish.dishpatch.shared.persistence.SqlFilters;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.Period;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Moves old records into the archive table and back (KAN-188). The application's login may not
 * delete orders, payments or audit events, so each move is a database function that deletes a row
 * only together with archiving it (V582). It spans every restaurant, so it runs only where no
 * tenant is bound.
 */
@Component
public class ArchivedRecordRows {

  private static final String COLUMNS =
      "id, kind, reference, occurred_at, anonymized, created_at, restored_until";

  private final TenantJdbc jdbc;

  /**
   * Creates the access to the archive.
   *
   * @param jdbc SQL across restaurants
   */
  public ArchivedRecordRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Archives the oldest finished orders with everything that belongs to them.
   *
   * @param keep how long orders stay
   * @param batch the most to archive
   * @param anonymize whether to leave out who ordered and where it went
   * @return how many were archived
   */
  public int archiveOrders(Period keep, int batch, boolean anonymize) {
    return jdbc.acrossTenants("SELECT archive_orders(CAST(:keep AS interval), :batch, :anonymize)")
        .param("keep", keep.toString())
        .param("batch", batch)
        .param("anonymize", anonymize)
        .query(Integer.class)
        .single();
  }

  /**
   * Archives the oldest events of the restaurants' audit logs.
   *
   * @param keep how long events stay
   * @param batch the most to archive
   * @return how many were archived
   */
  public int archiveAuditEvents(Period keep, int batch) {
    return jdbc.acrossTenants("SELECT archive_audit_events(CAST(:keep AS interval), :batch)")
        .param("keep", keep.toString())
        .param("batch", batch)
        .query(Integer.class)
        .single();
  }

  /**
   * Archives the oldest provider events that are finished.
   *
   * @param keep how long events stay after they finished
   * @param batch the most to archive
   * @return how many were archived
   */
  public int archiveIntegrationEvents(Period keep, int batch) {
    return jdbc.acrossTenants("SELECT archive_integration_events(CAST(:keep AS interval), :batch)")
        .param("keep", keep.toString())
        .param("batch", batch)
        .query(Integer.class)
        .single();
  }

  /**
   * A restaurant's archived records, newest first.
   *
   * @param tenantId the restaurant
   * @param filter which records
   * @param limit the most to return
   * @return the records
   */
  // The conditions are this class's own fixed text; every value is bound.
  @SuppressWarnings("InlineFormatString")
  public List<ArchivedRecord> list(UUID tenantId, ArchivedRecord.Filter filter, int limit) {
    SqlFilters conditions = new SqlFilters();
    conditions.add(filter.kind() == null ? null : filter.kind().name(), "kind = :kind", "kind");
    conditions.add(filter.reference(), "reference = :reference", "reference");
    conditions.add(time(filter.from()), "occurred_at >= :from", "from");
    conditions.add(time(filter.to()), "occurred_at < :to", "to");
    ArchivedRecord.Position after = filter.after();
    if (after != null) {
      conditions.add(
          "(occurred_at, id) < (:afterAt, :afterId)",
          Map.of("afterAt", time(after.occurredAt()), "afterId", after.id()));
    }
    String sql =
        """
        SELECT %s
          FROM archived_records
         WHERE tenant_id = :restaurantId%s
         ORDER BY occurred_at DESC, id DESC
         FETCH FIRST :limit ROWS ONLY
        """;
    return jdbc.acrossTenants(sql.formatted(COLUMNS, conditions.where()))
        .param("restaurantId", tenantId)
        .params(conditions.values())
        .param("limit", limit)
        .query(ArchivedRecordRows::read)
        .list();
  }

  /**
   * One of a restaurant's archived records.
   *
   * @param tenantId the restaurant
   * @param id the record
   * @return the record, or empty when the restaurant has none with this id in the archive
   */
  public Optional<ArchivedRecord> find(UUID tenantId, UUID id) {
    return jdbc.acrossTenants(
            "SELECT %s FROM archived_records WHERE tenant_id = :restaurantId AND id = :id"
                .formatted(COLUMNS))
        .param("restaurantId", tenantId)
        .param("id", id)
        .query(ArchivedRecordRows::read)
        .optional();
  }

  /**
   * Puts a record's rows back into the live tables; one that is back already stays longer.
   *
   * @param tenantId the restaurant
   * @param id the record
   * @param until when it may be archived again
   */
  public void restore(UUID tenantId, UUID id, Instant until) {
    jdbc.acrossTenants("SELECT restore_archived_record(:restaurantId, :id, :until)")
        .param("restaurantId", tenantId)
        .param("id", id)
        .param("until", time(until))
        .query((row, index) -> id)
        .single();
  }

  /**
   * What a customer ordered that is only in the archive, newest first.
   *
   * @param customer whose orders, in the bound restaurant
   * @param limit the most to return
   * @return the orders
   */
  public List<ArchivedOrder> ordersOf(CustomerIdentity customer, int limit) {
    return jdbc.sql(
            """
            SELECT reference, occurred_at,
                   CAST(document -> 'orders' -> 0 ->> 'total' AS numeric) AS total,
                   document -> 'orders' -> 0 ->> 'currency' AS currency,
                   ARRAY(SELECT line ->> 'item_name'
                           FROM jsonb_array_elements(document -> 'order_items') line
                          WHERE coalesce(line ->> 'change', '') <> 'REMOVED') AS items
              FROM archived_records
             WHERE tenant_id = :tenantId AND kind = 'ORDER' AND restored_until IS NULL
               AND (document -> 'orders' -> 0 ->> 'customer_id' = :customerId
                    OR document -> 'orders' -> 0 ->> 'guest_email' = :email)
             ORDER BY occurred_at DESC
             FETCH FIRST :limit ROWS ONLY
            """)
        .param("customerId", customer.userId().toString())
        .param("email", customer.email())
        .param("limit", limit)
        .query((row, index) ->
            new ArchivedOrder(
                row.getString("reference"),
                row.getObject("occurred_at", OffsetDateTime.class).toInstant(),
                row.getBigDecimal("total"),
                row.getString("currency"),
                List.of((String[]) row.getArray("items").getArray())))
        .list();
  }

  /**
   * Takes a deleted customer out of their archived orders for good.
   *
   * @param customer the customer, in the bound restaurant
   */
  public void erase(CustomerIdentity customer) {
    jdbc.sql(
            """
            SELECT erase_archived_customer(a.tenant_id, :customerId, :email)
              FROM (SELECT tenant_id FROM archived_records
                     WHERE tenant_id = :tenantId
                     FETCH FIRST ROW ONLY) a
            """)
        .param("customerId", customer.userId())
        .param("email", customer.email())
        .query(Integer.class)
        .optional();
  }

  /**
   * An archived order as its customer sees it in their data export.
   *
   * @param orderNumber the order number
   * @param placedAt when they placed it
   * @param total what it came to
   * @param currency the total's currency
   * @param items the names of what they ordered
   */
  public record ArchivedOrder(
      String orderNumber,
      Instant placedAt,
      BigDecimal total,
      String currency,
      List<String> items) {}

  private static ArchivedRecord read(ResultSet row, int index) throws SQLException {
    OffsetDateTime restoredUntil = row.getObject("restored_until", OffsetDateTime.class);
    return new ArchivedRecord(
        row.getObject("id", UUID.class),
        Kind.valueOf(row.getString("kind")),
        row.getString("reference"),
        row.getObject("occurred_at", OffsetDateTime.class).toInstant(),
        row.getBoolean("anonymized"),
        row.getObject("created_at", OffsetDateTime.class).toInstant(),
        restoredUntil == null ? null : restoredUntil.toInstant());
  }

  private static OffsetDateTime time(Instant at) {
    return at == null ? null : at.atOffset(ZoneOffset.UTC);
  }
}
