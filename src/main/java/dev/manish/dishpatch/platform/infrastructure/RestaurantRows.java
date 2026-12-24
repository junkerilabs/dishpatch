package dev.manish.dishpatch.platform.infrastructure;

import dev.manish.dishpatch.platform.domain.RestaurantFilter;
import dev.manish.dishpatch.platform.domain.RestaurantSummary;
import dev.manish.dishpatch.platform.domain.RestaurantSummary.MainDomain;
import dev.manish.dishpatch.platform.domain.RestaurantSummary.PlanName;
import dev.manish.dishpatch.platform.domain.TenantStatus;
import dev.manish.dishpatch.platform.domain.WaitingRestaurant;
import dev.manish.dishpatch.platform.domain.WaitingRestaurant.Reason;
import dev.manish.dishpatch.platform.domain.WaitingRestaurant.ReasonKind;
import dev.manish.dishpatch.shared.persistence.LikePatterns;
import dev.manish.dishpatch.shared.persistence.SqlFilters;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collector;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

/**
 * Reads the console's restaurant lists (KAN-320), a fixed number of queries for a page of any size.
 * Locations, payouts and orders come from their modules' published views (ADR 0002). The lists span
 * every restaurant, so they run only where no tenant is bound.
 */
// Conditions, orders and the shared subquery are this class's own fixed text; every value is bound.
// Each query is held in a local so its text block starts on its own line, as the style asks.
@SuppressWarnings("InlineFormatString")
@Component
public class RestaurantRows {

  /** The columns behind the properties a list may be sorted by. */
  private static final Map<String, String> SORT_COLUMNS =
      Map.of("name", "t.name", "slug", "t.slug", "createdAt", "t.created_at", "id", "t.id");

  private static final String SEARCH =
      """
      (lower(t.name) LIKE :pattern ESCAPE '\\'
       OR t.slug LIKE :pattern ESCAPE '\\'
       OR EXISTS (SELECT 1 FROM tenant_domains d
                   WHERE d.tenant_id = t.id AND d.domain LIKE :pattern ESCAPE '\\'))\
      """;

  private static final String ON_PLAN =
      """
      EXISTS (SELECT 1 FROM location_directory l
               WHERE l.tenant_id = t.id AND l.plan_id = :planId)\
      """;

  // What restaurants wait for, one row for each thing. Only an active one can need an operator.
  private static final String WAITING =
      """
      SELECT w.tenant_id, w.reason, w.since, w.subject
        FROM (SELECT d.tenant_id, 'DOMAIN_NOT_VERIFIED' AS reason, d.created_at AS since,
                     d.domain AS subject
                FROM tenant_domains d
               WHERE d.verified_at IS NULL
              UNION ALL
              SELECT l.tenant_id, 'BANK_DETAILS_MISSING', COALESCE(p.since, l.opened_at),
                     l.name
                FROM location_directory l
                LEFT JOIN payment_payout_directory p
                       ON p.tenant_id = l.tenant_id AND p.location_id = l.location_id
               WHERE p.location_id IS NULL OR NOT p.payouts_on
              UNION ALL
              SELECT q.tenant_id, 'DESIGN_REQUEST_OPEN', q.created_at, q.sent_by
                FROM design_requests q
               WHERE q.done_at IS NULL) w
        JOIN tenants a ON a.id = w.tenant_id AND a.status = 'ACTIVE'\
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the reader.
   *
   * @param jdbc SQL across restaurants
   */
  public RestaurantRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Pages restaurants with what an operator looks for first.
   *
   * @param filter which restaurants
   * @param pageable the page; its sort names only {@code name}, {@code slug}, {@code createdAt} and
   *     {@code id}
   * @param ordersSince the earliest order counted
   * @return one page
   */
  public Page<RestaurantSummary> list(
      RestaurantFilter filter, Pageable pageable, Instant ordersSince) {
    SqlFilters conditions = new SqlFilters();
    conditions.add(
        filter.status() == null ? null : filter.status().name(), "t.status = :status", "status");
    conditions.add(LikePatterns.containing(filter.text()), SEARCH, "pattern");
    conditions.add(filter.planId(), ON_PLAN, "planId");
    String sql =
        """
        SELECT t.id, t.slug, t.name, t.status, t.created_at, t.updated_at,
               d.domain, d.verified_at, l.locations, l.without_plan, l.without_payouts,
               (SELECT COUNT(*) FROM order_counted_orders o
                 WHERE o.tenant_id = t.id AND o.placed_at >= :ordersSince) AS orders
          FROM (SELECT t.* FROM tenants t WHERE 1 = 1%1$s
                 ORDER BY %2$s OFFSET :offset ROWS FETCH FIRST :limit ROWS ONLY) t
          LEFT JOIN LATERAL (
               SELECT m.domain, m.verified_at FROM tenant_domains m
                WHERE m.tenant_id = t.id
                ORDER BY CASE WHEN m.verified_at IS NULL THEN 1 ELSE 0 END, m.created_at, m.id
                FETCH FIRST 1 ROW ONLY) d ON TRUE
         CROSS JOIN LATERAL (
               SELECT COUNT(*) AS locations,
                      COALESCE(SUM(CASE WHEN x.plan_id IS NULL THEN 1 ELSE 0 END), 0)
                        AS without_plan,
                      COALESCE(SUM(CASE WHEN p.payouts_on THEN 0 ELSE 1 END), 0) AS without_payouts
                 FROM location_directory x
                 LEFT JOIN payment_payout_directory p
                        ON p.tenant_id = x.tenant_id AND p.location_id = x.location_id
                WHERE x.tenant_id = t.id) l
         ORDER BY %2$s
        """;
    List<Row> rows =
        jdbc.acrossTenants(sql.formatted(conditions.where(), order(pageable.getSort())))
            .params(conditions.values())
            .param("ordersSince", ordersSince.atOffset(ZoneOffset.UTC))
            .param("offset", pageable.getOffset())
            .param("limit", pageable.getPageSize())
            .query(RestaurantRows::row)
            .list();
    String count = "SELECT COUNT(*) FROM tenants t WHERE 1 = 1%s";
    long total =
        jdbc.acrossTenants(count.formatted(conditions.where()))
            .params(conditions.values())
            .query(Long.class)
            .single();
    Map<UUID, List<PlanName>> plans = plans(rows.stream().map(Row::id).toList());
    return new PageImpl<>(
        rows.stream().map(row -> row.with(plans.getOrDefault(row.id(), List.of()))).toList(),
        pageable,
        total);
  }

  /**
   * Pages the restaurants that need an operator, the one that has waited longest first.
   *
   * @param pageable the page; its sort is ignored
   * @return one page
   */
  public Page<WaitingRestaurant> waiting(Pageable pageable) {
    String sql =
        """
        SELECT t.id, t.slug, t.name, MIN(w.since) AS waiting_since
          FROM (%s) w JOIN tenants t ON t.id = w.tenant_id
         GROUP BY t.id, t.slug, t.name
         ORDER BY waiting_since, t.id
        OFFSET :offset ROWS FETCH FIRST :limit ROWS ONLY
        """;
    List<WaitingRestaurant> page =
        jdbc.acrossTenants(sql.formatted(WAITING))
            .param("offset", pageable.getOffset())
            .param("limit", pageable.getPageSize())
            .query((row, index) ->
                new WaitingRestaurant(
                    row.getObject("id", UUID.class),
                    row.getString("slug"),
                    row.getString("name"),
                    time(row, "waiting_since"),
                    List.of()))
            .list();
    Map<UUID, List<Reason>> reasons = reasons(page.stream().map(WaitingRestaurant::id).toList());
    String count = "SELECT COUNT(DISTINCT w.tenant_id) FROM (%s) w";
    long total = jdbc.acrossTenants(count.formatted(WAITING)).query(Long.class).single();
    return new PageImpl<>(
        page.stream()
            .map(tenant ->
                new WaitingRestaurant(
                    tenant.id(),
                    tenant.slug(),
                    tenant.name(),
                    tenant.waitingSince(),
                    reasons.getOrDefault(tenant.id(), List.of())))
            .toList(),
        pageable,
        total);
  }

  private Map<UUID, List<PlanName>> plans(Collection<UUID> tenantIds) {
    if (tenantIds.isEmpty()) {
      return Map.of();
    }
    return jdbc
        .acrossTenants(
            """
            SELECT DISTINCT l.tenant_id, p.id, p.name
              FROM location_directory l JOIN plans p ON p.id = l.plan_id
             WHERE l.tenant_id IN (:tenantIds)
             ORDER BY p.name, p.id
            """)
        .param("tenantIds", tenantIds)
        .query((row, index) ->
            Map.entry(
                row.getObject("tenant_id", UUID.class),
                new PlanName(row.getObject("id", UUID.class), row.getString("name"))))
        .stream()
        .collect(byTenant());
  }

  private Map<UUID, List<Reason>> reasons(Collection<UUID> tenantIds) {
    if (tenantIds.isEmpty()) {
      return Map.of();
    }
    String sql =
        """
        SELECT w.tenant_id, w.reason, w.since, w.subject FROM (%s) w
         WHERE w.tenant_id IN (:tenantIds)
         ORDER BY w.since, w.reason, w.subject
        """;
    return jdbc
        .acrossTenants(sql.formatted(WAITING))
        .param("tenantIds", tenantIds)
        .query((row, index) ->
            Map.entry(
                row.getObject("tenant_id", UUID.class),
                new Reason(
                    ReasonKind.valueOf(row.getString("reason")),
                    time(row, "since"),
                    row.getString("subject"))))
        .stream()
        .collect(byTenant());
  }

  private static <T> Collector<Map.Entry<UUID, T>, ?, Map<UUID, List<T>>> byTenant() {
    return Collectors.groupingBy(
        Map.Entry::getKey, Collectors.mapping(Map.Entry::getValue, Collectors.toList()));
  }

  private static String order(Sort sort) {
    return sort.stream()
        .map(order ->
            "%s %s".formatted(SORT_COLUMNS.get(order.getProperty()), order.getDirection().name()))
        .collect(Collectors.joining(", "));
  }

  private static Row row(ResultSet row, int index) throws SQLException {
    boolean verified = row.getObject("verified_at") != null;
    return new Row(
        row.getObject("id", UUID.class),
        row.getString("slug"),
        row.getString("name"),
        TenantStatus.valueOf(row.getString("status")),
        time(row, "created_at"),
        time(row, "updated_at"),
        Stream.ofNullable(row.getString("domain"))
            .map(name -> new MainDomain(name, verified))
            .toList(),
        row.getInt("locations"),
        row.getInt("without_plan"),
        row.getInt("without_payouts"),
        row.getLong("orders"));
  }

  private static Instant time(ResultSet row, String column) throws SQLException {
    return row.getObject(column, OffsetDateTime.class).toInstant();
  }

  /** A row before its plans, which are read for the whole page at once. */
  private record Row(
      UUID id,
      String slug,
      String name,
      TenantStatus status,
      Instant createdAt,
      Instant updatedAt,
      List<MainDomain> mainDomain,
      int locations,
      int withoutPlan,
      int withoutPayouts,
      long orders) {

    RestaurantSummary with(List<PlanName> plans) {
      return new RestaurantSummary(
          id,
          slug,
          name,
          status,
          createdAt,
          updatedAt,
          locations,
          plans,
          withoutPlan,
          mainDomain,
          withoutPayouts,
          orders);
    }
  }
}
