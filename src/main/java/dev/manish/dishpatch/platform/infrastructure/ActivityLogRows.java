package dev.manish.dishpatch.platform.infrastructure;

import dev.manish.dishpatch.platform.domain.ActivityEntry;
import dev.manish.dishpatch.platform.domain.ActivityEntry.ActorKind;
import dev.manish.dishpatch.platform.domain.ActivityFilter;
import dev.manish.dishpatch.shared.persistence.LikePatterns;
import dev.manish.dishpatch.shared.persistence.SqlFilters;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Reads both audit logs as one list for platform operators (KAN-163), newest first, with the names
 * of the person and the restaurant. The logs and the people are the identity module's published
 * views (ADR 0002). It spans every restaurant, so it runs only where no tenant is bound.
 */
@Component
public class ActivityLogRows {

  /** Rows an export reads from the database at a time. */
  private static final int EXPORT_FETCH_SIZE = 500;

  private static final String SEARCH =
      "(lower(t.name) LIKE :pattern ESCAPE '\\' OR lower(e.detail) LIKE :pattern ESCAPE '\\')";

  private static final String AFTER = "(e.created_at, e.id) < (:afterAt, :afterId)";

  private final TenantJdbc jdbc;

  /**
   * Creates the reader.
   *
   * @param jdbc SQL across restaurants
   */
  public ActivityLogRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The newest events.
   *
   * @param filter which events
   * @param limit the most to return
   * @return the events, newest first
   */
  public List<ActivityEntry> newest(ActivityFilter filter, int limit) {
    return query(conditions(filter), limit).query(ActivityLogRows::entry).list();
  }

  /**
   * The events that follow one, going back in time.
   *
   * @param filter which events
   * @param at the time of the event the previous page ended with
   * @param id that event
   * @param limit the most to return
   * @return the events, newest first
   */
  public List<ActivityEntry> after(ActivityFilter filter, Instant at, UUID id, int limit) {
    SqlFilters conditions = conditions(filter);
    conditions.add(AFTER, Map.of("afterAt", time(at), "afterId", id));
    return query(conditions, limit).query(ActivityLogRows::entry).list();
  }

  /**
   * Hands events to a consumer one by one as the database returns them, for an export. Run it in a
   * transaction, or the driver loads every row before the first.
   *
   * @param filter which events
   * @param limit the most to read
   * @param entries takes each event, newest first
   */
  public void each(ActivityFilter filter, int limit, Consumer<ActivityEntry> entries) {
    query(conditions(filter), limit)
        .withFetchSize(EXPORT_FETCH_SIZE)
        .query((RowCallbackHandler) row -> entries.accept(entry(row, 0)));
  }

  private static SqlFilters conditions(ActivityFilter filter) {
    SqlFilters conditions = new SqlFilters();
    conditions.add(filter.tenantId(), "e.tenant_id = :restaurantId", "restaurantId");
    conditions.add(filter.actorId(), "e.actor_id = :actorId", "actorId");
    conditions.add(
        filter.actorKind() == null ? null : filter.actorKind().name(),
        "e.actor_type = :actorType",
        "actorType");
    conditions.add(filter.action(), "e.action = :action", "action");
    conditions.add(
        filter.from() == null ? null : time(filter.from()), "e.created_at >= :from", "from");
    conditions.add(filter.to() == null ? null : time(filter.to()), "e.created_at < :to", "to");
    conditions.add(LikePatterns.containing(filter.text()), SEARCH, "pattern");
    return conditions;
  }

  // The conditions are this class's own fixed text; every value is bound.
  @SuppressWarnings("InlineFormatString")
  private JdbcClient.StatementSpec query(SqlFilters conditions, int limit) {
    String sql =
        """
        SELECT e.id, e.created_at, e.actor_type, e.actor_id,
               COALESCE(o.name, u.name) AS actor_name, e.tenant_id, t.name AS tenant_name,
               e.action, e.outcome, e.target_type, e.target_id,
               COALESCE(po.name, pu.name) AS target_name, e.detail, e.client_ip, e.request_id
          FROM identity_audit_log e
          LEFT JOIN identity_operator_directory o
                 ON e.actor_type = 'OPERATOR' AND o.operator_id = e.actor_id
          LEFT JOIN identity_user_directory u
                 ON e.actor_type = 'USER' AND u.user_id = e.actor_id
          LEFT JOIN identity_operator_directory po
                 ON e.target_type = 'operator'
                AND po.operator_id = CASE WHEN e.target_type = 'operator'
                                          THEN CAST(e.target_id AS uuid) END
          LEFT JOIN identity_user_directory pu
                 ON e.target_type IN ('user', 'user_role')
                AND pu.user_id = CASE WHEN e.target_type IN ('user', 'user_role')
                                      THEN CAST(SUBSTRING(e.target_id FROM 1 FOR 36) AS uuid) END
          LEFT JOIN tenants t ON t.id = e.tenant_id
         WHERE 1 = 1%s
         ORDER BY e.created_at DESC, e.id DESC
         FETCH FIRST :limit ROWS ONLY
        """;
    return jdbc.acrossTenants(sql.formatted(conditions.where()))
        .params(conditions.values())
        .param("limit", limit);
  }

  private static ActivityEntry entry(ResultSet row, int index) throws SQLException {
    ActorKind kind = ActorKind.valueOf(row.getString("actor_type"));
    return new ActivityEntry(
        row.getObject("id", UUID.class),
        row.getObject("created_at", OffsetDateTime.class).toInstant(),
        new ActivityEntry.Actor(
            kind,
            row.getObject("actor_id", UUID.class),
            kind == ActorKind.SYSTEM ? ActivityEntry.SYSTEM_NAME : row.getString("actor_name")),
        new ActivityEntry.Restaurant(
            row.getObject("tenant_id", UUID.class), row.getString("tenant_name")),
        row.getString("action"),
        AuditEvent.Outcome.valueOf(row.getString("outcome")),
        row.getString("target_type"),
        row.getString("target_id"),
        row.getString("target_name"),
        row.getString("detail"),
        row.getString("client_ip"),
        row.getString("request_id"));
  }

  private static OffsetDateTime time(Instant at) {
    return at.atOffset(ZoneOffset.UTC);
  }
}
