package dev.manish.dishpatch.platform.infrastructure;

import dev.manish.dishpatch.platform.domain.FeeReportFilter;
import dev.manish.dishpatch.platform.domain.OrderFeeMonth;
import dev.manish.dishpatch.platform.domain.OrderFeeMonth.Volume;
import dev.manish.dishpatch.platform.domain.ProcessingFeeDay;
import dev.manish.dishpatch.platform.domain.ReportedLocation;
import dev.manish.dishpatch.shared.persistence.SqlFilters;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

/**
 * Sums the operators' fee reports in the database (KAN-235, KAN-236), from the payment, order and
 * location modules' published views (ADR 0002). They span every restaurant, so they run only where
 * no tenant is bound.
 *
 * <p>The statements are standard SQL with bound values, except AT TIME ZONE, which turns a time
 * into the location's local day; no portable SQL does that.
 */
// The conditions and the shared subqueries are this class's own fixed text; every value is bound.
@SuppressWarnings("InlineFormatString")
@Component
public class FeeReportRows {

  private static final String FEE_DAYS =
      """
      SELECT f.tenant_id, f.location_id, f.day, f.currency,
             COUNT(*) AS orders,
             SUM(CASE WHEN f.actual_fee IS NULL THEN 1 ELSE 0 END) AS waiting_orders,
             COALESCE(SUM(CASE WHEN f.actual_fee IS NOT NULL THEN f.estimated_fee END), 0)
               AS estimated_fee,
             COALESCE(SUM(f.actual_fee), 0) AS actual_fee,
             COALESCE(SUM(f.difference), 0) AS difference
        FROM (SELECT p.*, CAST(p.paid_at AT TIME ZONE l.time_zone AS DATE) AS day
                FROM payment_processing_fees p
                JOIN location_names l
                  ON l.tenant_id = p.tenant_id AND l.location_id = p.location_id
               WHERE p.paid_at >= :start AND p.paid_at < :end) f
       WHERE f.day BETWEEN :from AND :to%s
       GROUP BY f.tenant_id, f.location_id, f.day, f.currency\
      """;

  // The groups follow the fee policy (FeeSchedules): paying in person comes before a zero total. An
  // order paid elsewhere is none of ours to charge for, so it is not counted (KAN-435).
  private static final String FEE_MONTHS =
      """
      SELECT f.tenant_id, f.location_id, f.fee_year, f.fee_month, f.currency,
             SUM(CASE WHEN f.fee_group = 'CASH' THEN 1 ELSE 0 END) AS cash_orders,
             SUM(CASE WHEN f.fee_group = 'CASH' THEN f.total ELSE 0 END) AS cash_total,
             SUM(CASE WHEN f.fee_group = 'ZERO_TOTAL' THEN 1 ELSE 0 END) AS zero_orders,
             SUM(CASE WHEN f.fee_group = 'ZERO_TOTAL' THEN f.total ELSE 0 END) AS zero_total,
             SUM(CASE WHEN f.fee_group = 'WAIVED' THEN 1 ELSE 0 END) AS waived_orders,
             SUM(CASE WHEN f.fee_group = 'WAIVED' THEN f.total ELSE 0 END) AS waived_total,
             SUM(CASE WHEN f.fee_group = 'FEE' THEN 1 ELSE 0 END) AS fee_orders,
             SUM(CASE WHEN f.fee_group = 'FEE' THEN f.total ELSE 0 END) AS fee_total,
             SUM(CASE WHEN f.fee_group = 'NO_FEE' THEN 1 ELSE 0 END) AS no_fee_orders,
             SUM(CASE WHEN f.fee_group = 'NO_FEE' THEN f.total ELSE 0 END) AS no_fee_total,
             SUM(f.dishpatch_fee) AS dishpatch_fees
        FROM (SELECT d.*,
                     EXTRACT(YEAR FROM d.day) AS fee_year,
                     EXTRACT(MONTH FROM d.day) AS fee_month,
                     CASE WHEN d.payment_method <> 'ONLINE' THEN 'CASH'
                          WHEN d.total = 0 THEN 'ZERO_TOTAL'
                          WHEN d.no_dishpatch_fee_reason = 'WAIVED' THEN 'WAIVED'
                          WHEN d.dishpatch_fee > 0 THEN 'FEE'
                          ELSE 'NO_FEE' END AS fee_group
                FROM (SELECT o.*, CAST(o.placed_at AT TIME ZONE l.time_zone AS DATE) AS day
                        FROM order_counted_orders o
                        JOIN location_names l
                          ON l.tenant_id = o.tenant_id AND l.location_id = o.location_id
                       WHERE o.placed_at >= :start AND o.placed_at < :end
                         AND o.payment_method <> 'ELSEWHERE') d) f
       WHERE f.day BETWEEN :from AND :to%s
       GROUP BY f.tenant_id, f.location_id, f.fee_year, f.fee_month, f.currency\
      """;

  private static final String PAGE =
      """
      SELECT r.*, t.name AS tenant_name, n.name AS location_name
        FROM (%s) r
        JOIN tenants t ON t.id = r.tenant_id
        JOIN location_names n ON n.tenant_id = r.tenant_id AND n.location_id = r.location_id
       ORDER BY %s, t.name, n.name, r.location_id, r.currency
      OFFSET :offset ROWS FETCH FIRST :limit ROWS ONLY
      """;

  private static final String COUNT = "SELECT COUNT(*) FROM (%s) r";

  private final TenantJdbc jdbc;

  /**
   * Creates the reader.
   *
   * @param jdbc SQL across restaurants
   */
  public FeeReportRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Estimated and actual processing fees per location and day, newest day first.
   *
   * @param filter which payments
   * @param pageable the page; its sort is ignored
   * @return one page
   */
  public Page<ProcessingFeeDay> processingFees(FeeReportFilter filter, Pageable pageable) {
    return page(
        FEE_DAYS,
        "r.day DESC",
        filter,
        pageable,
        (row, index) ->
            new ProcessingFeeDay(
                location(row),
                row.getObject("day", LocalDate.class),
                row.getString("currency"),
                row.getLong("orders"),
                row.getLong("waiting_orders"),
                row.getBigDecimal("estimated_fee"),
                row.getBigDecimal("actual_fee"),
                row.getBigDecimal("difference")));
  }

  /**
   * Orders with and without a Dishpatch fee per location and month, newest month first.
   *
   * @param filter which orders
   * @param pageable the page; its sort is ignored
   * @return one page
   */
  public Page<OrderFeeMonth> orderFees(FeeReportFilter filter, Pageable pageable) {
    return page(
        FEE_MONTHS,
        "r.fee_year DESC, r.fee_month DESC",
        filter,
        pageable,
        (row, index) ->
            new OrderFeeMonth(
                location(row),
                YearMonth.of(row.getInt("fee_year"), row.getInt("fee_month")),
                row.getString("currency"),
                volume(row, "cash"),
                volume(row, "zero"),
                volume(row, "waived"),
                volume(row, "fee"),
                volume(row, "no_fee"),
                row.getBigDecimal("dishpatch_fees")));
  }

  private <T> Page<T> page(
      String sums, String order, FeeReportFilter filter, Pageable pageable, RowMapper<T> mapper) {
    SqlFilters conditions = new SqlFilters();
    filter
        .tenantId()
        .ifPresent(id -> conditions.add(id, "f.tenant_id = :restaurantId", "restaurantId"));
    filter
        .locationId()
        .ifPresent(id -> conditions.add(id, "f.location_id = :locationId", "locationId"));
    Map<String, Object> values = new HashMap<>(conditions.values());
    // Wide enough for any time zone; the local day then decides.
    values.put("start", startOfDay(filter.from().minusDays(1)));
    values.put("end", startOfDay(filter.to().plusDays(2)));
    values.put("from", filter.from());
    values.put("to", filter.to());
    String filtered = sums.formatted(conditions.where());
    List<T> rows =
        jdbc.acrossTenants(PAGE.formatted(filtered, order))
            .params(values)
            .param("offset", pageable.getOffset())
            .param("limit", pageable.getPageSize())
            .query(mapper)
            .list();
    long total =
        jdbc.acrossTenants(COUNT.formatted(filtered)).params(values).query(Long.class).single();
    return new PageImpl<>(rows, pageable, total);
  }

  private static OffsetDateTime startOfDay(LocalDate day) {
    return day.atStartOfDay(ZoneOffset.UTC).toOffsetDateTime();
  }

  private static ReportedLocation location(ResultSet row) throws SQLException {
    return new ReportedLocation(
        row.getObject("tenant_id", UUID.class),
        row.getString("tenant_name"),
        row.getObject("location_id", UUID.class),
        row.getString("location_name"));
  }

  private static Volume volume(ResultSet row, String group) throws SQLException {
    return new Volume(
        row.getLong("%s_orders".formatted(group)), row.getBigDecimal("%s_total".formatted(group)));
  }
}
