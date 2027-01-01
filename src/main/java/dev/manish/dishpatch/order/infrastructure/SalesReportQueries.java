package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.domain.GivenDiscount;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.order.domain.SalesFilter;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;
import org.springframework.stereotype.Repository;

/**
 * Sums orders by local weekday and hour, and the items sold (KAN-316). An order counts as a sale by
 * the same rule as {@link OrderAnalyticsQueries}: not cancelled, and paid if paid by card.
 *
 * <p>The statements are standard SQL with bound values, except AT TIME ZONE and ISODOW, which turn
 * each order's time into the location's local hour and weekday; no portable SQL does that.
 *
 * <p>Days that are over are normally read from the summaries instead ({@link SalesDayQueries}).
 *
 * <p>Known shortcut: whether a guest ordered before is still looked up by index for every order in
 * the range. A restaurant with millions of orders a year needs each guest's first order at each
 * location kept instead. The tax is read from the orders too, so it leaves out orders that were
 * archived.
 */
@Repository
public class SalesReportQueries {

  static final String CELLS =
      """
      SELECT currency,
             weekday,
             hour_of_day,
             fulfillment,
             payment_method,
             channel,
             SUM(counted) AS orders,
             COALESCE(SUM(CASE WHEN counted = 1 THEN total END), 0) AS sales,
             COALESCE(SUM(CASE WHEN counted = 1 THEN subtotal - discount END), 0) AS food_sales,
             COALESCE(SUM(CASE WHEN counted = 1 THEN discount END), 0) AS discount,
             COALESCE(SUM(CASE WHEN counted = 1 THEN loyalty_discount END), 0) AS loyalty_discount,
             SUM(CASE WHEN counted = 1 AND coupon_id IS NOT NULL THEN 1 ELSE 0 END) AS promo_orders,
             SUM(cancelled) AS cancelled_orders,
             COALESCE(SUM(CASE WHEN cancelled = 1 THEN total END), 0) AS cancelled_amount,
             COALESCE(SUM(refunded_amount), 0) AS refunded,
             SUM(CASE WHEN counted = 1 AND catering_date IS NOT NULL THEN 1 ELSE 0 END)
                 AS catering_orders,
             COALESCE(SUM(CASE WHEN counted = 1 AND catering_date IS NOT NULL THEN total END), 0)
                 AS catering_sales,
             COUNT(time_to_ready) AS ready_orders,
             COALESCE(SUM(EXTRACT(DAY FROM time_to_ready) * 86400
                          + EXTRACT(HOUR FROM time_to_ready) * 3600
                          + EXTRACT(MINUTE FROM time_to_ready) * 60
                          + EXTRACT(SECOND FROM time_to_ready)), 0) AS ready_seconds
        FROM (SELECT o.*,
                     CASE WHEN o.counted = 1 AND o.requested_time IS NULL
                          THEN (SELECT MIN(h.changed_at)
                                  FROM order_status_history h
                                 WHERE h.tenant_id = o.tenant_id
                                   AND h.order_id = o.id
                                   AND h.to_status IN ('READY', 'READY_FOR_PICKUP'))
                                 - COALESCE(o.received_at, o.placed_at)
                      END AS time_to_ready
                FROM (SELECT o.id,
                             o.tenant_id,
                             o.placed_at,
                             o.received_at,
                             o.requested_time,
                             o.catering_date,
                             o.currency,
                             o.fulfillment,
                             o.payment_method,
                             o.channel,
                             o.total,
                             o.subtotal,
                             o.discount,
                             l.loyalty_discount,
                             o.refunded_amount,
                             o.coupon_id,
                             EXTRACT(ISODOW FROM o.placed_at AT TIME ZONE :zone) AS weekday,
                             EXTRACT(HOUR FROM o.placed_at AT TIME ZONE :zone) AS hour_of_day,
                             CASE WHEN o.status = 'CANCELLED' THEN 1 ELSE 0 END AS cancelled,
                             CASE WHEN o.status <> 'CANCELLED'
                                   AND NOT (o.payment_method = 'ONLINE'
                                            AND o.payment_status IN ('PENDING', 'FAILED'))
                                  THEN 1 ELSE 0 END AS counted
                        FROM orders o
                        LEFT JOIN loyalty_order_discounts l
                          ON l.tenant_id = o.tenant_id
                         AND l.order_id = o.id
                       WHERE o.tenant_id = :tenantId
                         AND o.location_id IN (:locationIds)
                         AND o.placed_at >= :fromInstant
                         AND o.placed_at < :toInstant
                         AND o.channel IN (:channels)
                         AND o.payment_method IN (:paymentMethods)) AS o) AS o
       GROUP BY currency, weekday, hour_of_day, fulfillment, payment_method, channel
      """;

  // Who counts as returning depends on the locations the caller may see, so it can't be added up
  // ahead of time like the rest.
  static final String RETURNING =
      """
      SELECT currency, COUNT(*) AS orders
        FROM (SELECT o.id,
                     o.tenant_id,
                     o.placed_at,
                     o.currency,
                     u.user_id AS account_id,
                     COALESCE(o.guest_email, u.email) AS email
                FROM orders o
                LEFT JOIN identity_user_directory u
                  ON u.tenant_id = o.tenant_id
                 AND (u.user_id = o.customer_id
                      OR (o.customer_id IS NULL AND u.email = o.guest_email))
               WHERE o.tenant_id = :tenantId
                 AND o.location_id IN (:locationIds)
                 AND o.placed_at >= :fromInstant
                 AND o.placed_at < :toInstant
                 AND o.channel IN (:channels)
                 AND o.payment_method IN (:paymentMethods)
                 AND o.status <> 'CANCELLED'
                 AND NOT (o.payment_method = 'ONLINE'
                          AND o.payment_status IN ('PENDING', 'FAILED'))) AS o
       WHERE EXISTS (SELECT 1
                       FROM orders p
                      WHERE p.tenant_id = o.tenant_id
                        AND p.customer_id = o.account_id
                        AND p.location_id IN (:guestLocationIds)
                        AND (p.placed_at < o.placed_at
                             OR (p.placed_at = o.placed_at AND p.id < o.id))
                        AND p.status <> 'CANCELLED'
                        AND NOT (p.payment_method = 'ONLINE'
                                 AND p.payment_status IN ('PENDING', 'FAILED')))
          OR EXISTS (SELECT 1
                       FROM orders p
                      WHERE p.tenant_id = o.tenant_id
                        AND p.guest_email = o.email
                        AND p.location_id IN (:guestLocationIds)
                        AND (p.placed_at < o.placed_at
                             OR (p.placed_at = o.placed_at AND p.id < o.id))
                        AND p.status <> 'CANCELLED'
                        AND NOT (p.payment_method = 'ONLINE'
                                 AND p.payment_status IN ('PENDING', 'FAILED')))
       GROUP BY currency
      """;

  // The summaries do not keep the tax or the orders without a guest's details, which only a till
  // takes, so they are added up from the orders, by the same index as CELLS.
  static final String TAX =
      """
      SELECT o.currency,
             SUM(o.tax) AS tax,
             SUM(CASE WHEN o.payment_method IN (:deliveryServices) THEN o.tax ELSE 0 END)
                 AS delivery_service_tax,
             SUM(CASE WHEN o.customer_id IS NULL AND o.guest_email IS NULL THEN 1 ELSE 0 END)
                 AS walk_ins,
             SUM(o.tip) AS tips,
             SUM(o.service_charge) AS service_charges,
             COALESCE(SUM(o.subtotal - o.discount) FILTER (WHERE o.tax_exempt_name IS NOT NULL), 0)
                 AS exempt_sales
        FROM orders o
       WHERE o.tenant_id = :tenantId
         AND o.location_id IN (:locationIds)
         AND o.placed_at >= :fromInstant
         AND o.placed_at < :toInstant
         AND o.channel IN (:channels)
         AND o.payment_method IN (:paymentMethods)
         AND o.status <> 'CANCELLED'
         AND NOT (o.payment_method = 'ONLINE' AND o.payment_status IN ('PENDING', 'FAILED'))
       GROUP BY o.currency
      """;

  // Few orders have one, and like the tax it is not in the summaries (KAN-376).
  // What staff took off: off whole orders and off single dishes. A dish counts as free when nothing
  // was left to pay for it.
  private static final String GIVEN =
      """
      WITH sold AS (
          SELECT o.*
            FROM orders o
           WHERE o.tenant_id = :tenantId
             AND o.location_id IN (:locationIds)
             AND o.placed_at >= :fromInstant
             AND o.placed_at < :toInstant
             AND o.channel IN (:channels)
             AND o.payment_method IN (:paymentMethods)
             AND o.status <> 'CANCELLED'),
      given AS (
          SELECT o.id AS order_id,
                 o.currency,
                 o.staff_discount_reason AS reason,
                 o.staff_discount_by AS given_by,
                 o.staff_discount AS amount,
                 0 AS free_dishes,
                 TRUE AS whole_order
            FROM sold o
           WHERE o.staff_discount_reason IS NOT NULL
           UNION ALL
          SELECT o.id,
                 o.currency,
                 i.staff_discount_reason,
                 i.staff_discount_by,
                 i.staff_discount,
                 CASE WHEN i.staff_discount_kind = 'FREE'
                      THEN LEAST(i.staff_discount_units, i.quantity)
                      WHEN i.staff_discount = i.line_total THEN i.quantity
                      ELSE 0 END,
                 FALSE
            FROM sold o
            JOIN order_items i
              ON i.tenant_id = o.tenant_id
             AND i.order_id = o.id
             AND i.staff_discount IS NOT NULL
           WHERE o.line_discounts > 0)
      """;

  static final String STAFF_DISCOUNTS =
      """
      %s
      SELECT currency,
             reason,
             COUNT(DISTINCT order_id) AS orders,
             SUM(amount) AS amount
        FROM given
       GROUP BY currency, reason
      """
          .formatted(GIVEN);

  static final String DISCOUNTS_BY_PERSON =
      """
      %s
      SELECT currency,
             given_by,
             COUNT(DISTINCT order_id) AS orders,
             SUM(amount) AS amount,
             COALESCE(SUM(amount) FILTER (WHERE whole_order), 0) AS whole_orders,
             COALESCE(SUM(amount) FILTER (WHERE NOT whole_order AND free_dishes = 0), 0)
                 AS dishes,
             SUM(free_dishes) AS free_dishes,
             COALESCE(SUM(amount) FILTER (WHERE free_dishes > 0), 0) AS free_amount
        FROM given
       GROUP BY currency, given_by
      """
          .formatted(GIVEN);

  // Each order that had no sales tax because its buyer is exempt, for the restaurant's accountant.
  static final String TAX_EXEMPT =
      """
      SELECT o.currency,
             o.id,
             o.order_number,
             o.placed_at,
             o.tax_exempt_name,
             o.tax_exempt_number,
             o.subtotal - o.discount AS food_sales,
             o.refunded_amount
        FROM orders o
       WHERE o.tenant_id = :tenantId
         AND o.location_id IN (:locationIds)
         AND o.placed_at >= :fromInstant
         AND o.placed_at < :toInstant
         AND o.channel IN (:channels)
         AND o.payment_method IN (:paymentMethods)
         AND o.status <> 'CANCELLED'
         AND o.tax_exempt_name IS NOT NULL
       ORDER BY o.placed_at DESC, o.id DESC
       LIMIT :most
      """;

  // Few orders have one, and the summaries only keep that it was one of the location's own
  // (KAN-461).
  static final String CUSTOM_TENDERS =
      """
      SELECT currency,
             custom_tender_id,
             custom_tender_name,
             MAX(placed_at) AS last_paid,
             SUM(counted) AS orders,
             COALESCE(SUM(CASE WHEN counted = 1 THEN total END), 0) AS sales,
             COALESCE(SUM(CASE WHEN counted = 1 THEN subtotal - discount END), 0) AS food_sales,
             COALESCE(SUM(refunded_amount), 0) AS refunded
        FROM (SELECT o.*, CASE WHEN o.status = 'CANCELLED' THEN 0 ELSE 1 END AS counted
                FROM orders o
               WHERE o.tenant_id = :tenantId
                 AND o.location_id IN (:locationIds)
                 AND o.placed_at >= :fromInstant
                 AND o.placed_at < :toInstant
                 AND o.channel IN (:channels)
                 AND o.payment_method IN (:paymentMethods)
                 AND o.custom_tender_id IS NOT NULL) AS o
       GROUP BY currency, custom_tender_id, custom_tender_name
      """;

  // What the card machine, the drawers and the delivery services really took, which the payment
  // module's view says. An order paid in several ways counts here with each of its payments.
  static final String TILL_PAYMENTS =
      """
      SELECT p.currency,
             p.paid_with,
             p.custom_tender_name,
             COUNT(*) AS payments,
             SUM(p.amount) AS amount,
             SUM(p.tip) AS tips,
             SUM(p.refunded) AS refunded
        FROM orders o
        JOIN till_payments p
          ON p.tenant_id = o.tenant_id
         AND p.order_id = o.id
         AND p.amount > 0
       WHERE o.tenant_id = :tenantId
         AND o.location_id IN (:locationIds)
         AND o.placed_at >= :fromInstant
         AND o.placed_at < :toInstant
         AND o.channel IN (:channels)
         AND o.payment_method IN (:paymentMethods)
       GROUP BY p.currency, p.paid_with, p.custom_tender_name
      """;

  static final String ITEMS =
      """
      SELECT o.currency,
             i.menu_item_id,
             i.item_name,
             MAX(o.placed_at) AS last_sold,
             SUM(i.quantity) AS sold,
             SUM(i.line_total - i.discount_share) AS food_sales
        FROM orders o
        JOIN order_items i
          ON i.tenant_id = o.tenant_id
         AND i.order_id = o.id
         AND coalesce(i.change, '') <> 'REMOVED'
       WHERE o.tenant_id = :tenantId
         AND o.location_id IN (:locationIds)
         AND o.placed_at >= :fromInstant
         AND o.placed_at < :toInstant
         AND o.channel IN (:channels)
         AND o.payment_method IN (:paymentMethods)
         AND o.status <> 'CANCELLED'
         AND NOT (o.payment_method = 'ONLINE' AND o.payment_status IN ('PENDING', 'FAILED'))
       GROUP BY o.currency, i.menu_item_id, i.item_name
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the queries.
   *
   * @param jdbc runs SQL in the bound tenant
   */
  public SalesReportQueries(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Orders summed by the weekday and hour they were placed.
   *
   * @param window the locations and times
   * @param zone the time zone all of the locations are in
   * @return the sums, in no order
   */
  @BoundedResult("one row per weekday, hour, fulfillment, payment method, channel, currency")
  public List<Cell> cells(Window window, ZoneId zone) {
    return bind(CELLS, window).param("zone", zone.getId()).query((rs, row) -> cell(rs)).list();
  }

  /**
   * Orders from guests who had ordered before, per currency.
   *
   * @param window the locations and times
   * @param guestLocationIds where an earlier order makes a guest a returning one
   * @return how many of the orders that count as sales were theirs, by currency code
   */
  public Map<String, Integer> returningOrders(Window window, Collection<UUID> guestLocationIds) {
    return bind(RETURNING, window)
        .param("guestLocationIds", guestLocationIds)
        .query((rs, row) -> Map.entry(rs.getString("currency"), rs.getInt("orders")))
        .list()
        .stream()
        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  /**
   * The tax charged on orders and how many were nobody's in particular, per currency.
   *
   * @param window the locations and times
   * @return the sums of the orders that count as sales, by currency code
   */
  public Map<String, TaxRow> tax(Window window) {
    return bind(TAX, window)
        .param("deliveryServices", names(PaymentMethod.DELIVERY_SERVICES))
        .query((rs, row) ->
            Map.entry(
                rs.getString("currency"),
                new TaxRow(
                    rs.getBigDecimal("tax"),
                    rs.getBigDecimal("delivery_service_tax"),
                    rs.getInt("walk_ins"),
                    rs.getBigDecimal("tips"),
                    rs.getBigDecimal("service_charges"),
                    rs.getBigDecimal("exempt_sales"))))
        .list()
        .stream()
        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  /**
   * What staff took off orders, by reason.
   *
   * @param window the locations and times
   * @return the sums, in no order
   */
  @BoundedResult("one row per reason and currency")
  public List<StaffDiscountRow> staffDiscounts(Window window) {
    return bind(STAFF_DISCOUNTS, window)
        .query((rs, row) ->
            new StaffDiscountRow(
                rs.getString("currency"),
                GivenDiscount.Reason.valueOf(rs.getString("reason")),
                rs.getInt("orders"),
                rs.getBigDecimal("amount")))
        .list();
  }

  /**
   * What staff took off, by who did.
   *
   * @param window the locations and times
   * @return the sums, in no order
   */
  @BoundedResult("one row per staff member and currency")
  public List<PersonDiscountRow> discountsByPerson(Window window) {
    return bind(DISCOUNTS_BY_PERSON, window)
        .query((rs, row) ->
            new PersonDiscountRow(
                rs.getString("currency"),
                Optional.ofNullable(rs.getObject("given_by", UUID.class)),
                rs.getInt("orders"),
                rs.getBigDecimal("amount"),
                rs.getBigDecimal("whole_orders"),
                rs.getBigDecimal("dishes"),
                rs.getInt("free_dishes"),
                rs.getBigDecimal("free_amount")))
        .list();
  }

  /**
   * The orders without sales tax because their buyer is exempt from it.
   *
   * @param window the locations and times
   * @param most how many at most
   * @return the orders, newest first
   */
  @BoundedResult("the caller says how many at most")
  public List<TaxExemptRow> taxExempt(Window window, int most) {
    return bind(TAX_EXEMPT, window)
        .param("most", most)
        .query((rs, row) ->
            new TaxExemptRow(
                rs.getString("currency"),
                rs.getObject("id", UUID.class),
                rs.getString("order_number"),
                rs.getTimestamp("placed_at").toInstant(),
                rs.getString("tax_exempt_name"),
                rs.getString("tax_exempt_number"),
                rs.getBigDecimal("food_sales"),
                rs.getBigDecimal("refunded_amount")))
        .list();
  }

  /**
   * What was paid with the locations' own ways to pay.
   *
   * @param window the locations and times
   * @return the sums, in no order
   */
  @BoundedResult("one row per way to pay, name it had and currency")
  public List<CustomTenderRow> customTenders(Window window) {
    return bind(CUSTOM_TENDERS, window)
        .query((rs, row) ->
            new CustomTenderRow(
                rs.getString("currency"),
                rs.getObject("custom_tender_id", UUID.class),
                rs.getString("custom_tender_name"),
                rs.getTimestamp("last_paid").toInstant(),
                rs.getInt("orders"),
                rs.getBigDecimal("sales"),
                rs.getBigDecimal("food_sales"),
                rs.getBigDecimal("refunded")))
        .list();
  }

  /**
   * What tills took for the orders, by the way each payment was made.
   *
   * @param window the locations and times
   * @return the sums, in no order
   */
  @BoundedResult("one row per way to pay and currency")
  public List<TillPaymentRow> tillPayments(Window window) {
    return bind(TILL_PAYMENTS, window)
        .query((rs, row) ->
            new TillPaymentRow(
                rs.getString("currency"),
                rs.getString("paid_with"),
                rs.getString("custom_tender_name"),
                rs.getInt("payments"),
                rs.getBigDecimal("amount"),
                rs.getBigDecimal("tips"),
                rs.getBigDecimal("refunded")))
        .list();
  }

  /** One row of {@link #CELLS}, or of the summaries, which name their columns the same. */
  static Cell cell(ResultSet rs) throws SQLException {
    return new Cell(
        rs.getString("currency"),
        DayOfWeek.of(rs.getInt("weekday")),
        rs.getInt("hour_of_day"),
        Fulfillment.valueOf(rs.getString("fulfillment")),
        PaymentMethod.valueOf(rs.getString("payment_method")),
        OrderChannel.valueOf(rs.getString("channel")),
        new Sums(
            rs.getInt("orders"),
            rs.getBigDecimal("sales"),
            rs.getBigDecimal("food_sales"),
            rs.getBigDecimal("discount"),
            rs.getBigDecimal("loyalty_discount"),
            rs.getInt("promo_orders"),
            rs.getInt("cancelled_orders"),
            rs.getBigDecimal("cancelled_amount"),
            rs.getBigDecimal("refunded"),
            rs.getInt("catering_orders"),
            rs.getBigDecimal("catering_sales"),
            rs.getInt("ready_orders"),
            rs.getBigDecimal("ready_seconds")));
  }

  /**
   * What was sold, per item and the name it had.
   *
   * @param window the locations and times
   * @return the items, in no order
   */
  @BoundedResult("one row per menu item sold and name it had")
  public List<ItemRow> items(Window window) {
    return bind(ITEMS, window).query((rs, row) -> item(rs)).list();
  }

  /** One row of {@link #ITEMS}, or of the summaries, which name their columns the same. */
  static ItemRow item(ResultSet rs) throws SQLException {
    return new ItemRow(
        rs.getString("currency"),
        rs.getObject("menu_item_id", UUID.class),
        rs.getString("item_name"),
        rs.getTimestamp("last_sold").toInstant(),
        rs.getInt("sold"),
        rs.getBigDecimal("food_sales"));
  }

  private StatementSpec bind(String sql, Window window) {
    return filtered(jdbc.sql(sql), window.filter())
        .param("locationIds", window.locationIds())
        .param("fromInstant", Timestamp.from(window.start()))
        .param("toInstant", Timestamp.from(window.end()));
  }

  /** Binds {@code :channels} and {@code :paymentMethods}. */
  static StatementSpec filtered(StatementSpec statement, SalesFilter filter) {
    return statement
        .param("channels", filter.channels().stream().map(Enum::name).toList())
        .param("paymentMethods", names(filter.paymentMethods()));
  }

  private static List<String> names(Set<PaymentMethod> methods) {
    return methods.stream().map(Enum::name).toList();
  }

  /**
   * What the summaries do not keep of the orders in one currency.
   *
   * @param tax the tax charged, before refunds
   * @param deliveryServiceTax the part of it on orders that a delivery service was paid for
   * @param walkIns orders with neither an account nor an email address
   * @param tips the tips on them, before refunds
   * @param serviceCharges the service charges on them, before refunds
   * @param exemptSales the food and drink, after discounts, of those without sales tax because
   *     their buyer is exempt (KAN-491)
   */
  public record TaxRow(
      BigDecimal tax,
      BigDecimal deliveryServiceTax,
      int walkIns,
      BigDecimal tips,
      BigDecimal serviceCharges,
      BigDecimal exemptSales) {

    /** No orders. */
    public static final TaxRow NONE =
        new TaxRow(
            BigDecimal.ZERO, BigDecimal.ZERO, 0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);

    /**
     * These orders and more.
     *
     * @param more the others
     * @return both together
     */
    public TaxRow plus(TaxRow more) {
      return new TaxRow(
          tax.add(more.tax),
          deliveryServiceTax.add(more.deliveryServiceTax),
          walkIns + more.walkIns,
          tips.add(more.tips),
          serviceCharges.add(more.serviceCharges),
          exemptSales.add(more.exemptSales));
    }
  }

  /**
   * An order without sales tax, for a buyer who is exempt from it.
   *
   * @param currency the order's currency code
   * @param orderId the order
   * @param orderNumber the number people call it by
   * @param placedAt when it was placed
   * @param name who bought
   * @param number the number of their exemption certificate
   * @param foodSales its food and drink after discounts
   * @param refunded what was given back of it
   */
  public record TaxExemptRow(
      String currency,
      UUID orderId,
      String orderNumber,
      Instant placedAt,
      String name,
      String number,
      BigDecimal foodSales,
      BigDecimal refunded) {}

  /**
   * What staff took off orders for one reason.
   *
   * @param currency the orders' currency code
   * @param reason why
   * @param orders how many orders
   * @param amount what came off them, before tax
   */
  public record StaffDiscountRow(
      String currency, GivenDiscount.Reason reason, int orders, BigDecimal amount) {}

  /**
   * What one staff member took off.
   *
   * @param currency the orders' currency code
   * @param person who, or empty for discounts from before orders kept that
   * @param orders how many orders it came off
   * @param amount all that came off, before tax
   * @param wholeOrders the part of it that came off whole orders
   * @param dishes the part that came off dishes that still cost something
   * @param freeDishes how many dishes they gave away
   * @param freeAmount what those cost
   */
  public record PersonDiscountRow(
      String currency,
      Optional<UUID> person,
      int orders,
      BigDecimal amount,
      BigDecimal wholeOrders,
      BigDecimal dishes,
      int freeDishes,
      BigDecimal freeAmount) {

    /**
     * These and more of the same person's.
     *
     * @param more the others
     * @return both together
     */
    public PersonDiscountRow plus(PersonDiscountRow more) {
      return new PersonDiscountRow(
          currency,
          person,
          orders + more.orders,
          amount.add(more.amount),
          wholeOrders.add(more.wholeOrders),
          dishes.add(more.dishes),
          freeDishes + more.freeDishes,
          freeAmount.add(more.freeAmount));
    }
  }

  /**
   * What was paid with one of a location's own ways to pay, under one name.
   *
   * @param currency the orders' currency code
   * @param tenderId which way to pay
   * @param name the name on the orders
   * @param lastPaid when the last of the orders was placed
   * @param orders orders that count as sales
   * @param sales their totals
   * @param foodSales their food and drink after discounts, before tax, tips and fees
   * @param refunded money given back on any of the orders
   */
  public record CustomTenderRow(
      String currency,
      UUID tenderId,
      String name,
      Instant lastPaid,
      int orders,
      BigDecimal sales,
      BigDecimal foodSales,
      BigDecimal refunded) {}

  /**
   * What tills took in one way.
   *
   * @param currency the payments' currency code
   * @param paidWith the payment module's name for the way, such as {@code CARD_MACHINE}
   * @param tenderName what the location's own way to pay is called, or {@code null}
   * @param payments how many payments
   * @param amount what they came to, tips included, before refunds
   * @param tips the tips in it
   * @param refunded what was refunded of them
   */
  public record TillPaymentRow(
      String currency,
      String paidWith,
      @Nullable String tenderName,
      int payments,
      BigDecimal amount,
      BigDecimal tips,
      BigDecimal refunded) {}

  /**
   * Orders of some locations between two moments.
   *
   * @param locationIds the locations, at least one
   * @param start the first moment
   * @param end the moment after the last
   * @param filter which of them
   */
  public record Window(
      Collection<UUID> locationIds, Instant start, Instant end, SalesFilter filter) {}

  /**
   * The orders placed in one hour of one weekday, in one way.
   *
   * @param currency the orders' currency code
   * @param weekday the local weekday
   * @param hour the local hour, from 0
   * @param fulfillment pickup or delivery
   * @param paymentMethod how they were paid
   * @param channel where they were placed
   * @param sums what they came to
   */
  public record Cell(
      String currency,
      DayOfWeek weekday,
      int hour,
      Fulfillment fulfillment,
      PaymentMethod paymentMethod,
      OrderChannel channel,
      Sums sums) {}

  /**
   * What some orders came to.
   *
   * @param orders orders that count as sales
   * @param sales their totals
   * @param foodSales their food and drink after discounts, before tax, tips and fees
   * @param discount what coupons and rewards took off them
   * @param loyaltyDiscount how much of {@code discount} came from the rewards program
   * @param promoOrders how many used a promo code
   * @param cancelledOrders cancelled orders
   * @param cancelledAmount what the cancelled orders came to
   * @param refunded money given back on any of the orders
   * @param cateringOrders how many of {@code orders} were for catering
   * @param cateringSales how much of {@code sales} was catering
   * @param readyOrders how many orders for right away were made ready
   * @param readySeconds the seconds those took from being placed, added up
   */
  public record Sums(
      int orders,
      BigDecimal sales,
      BigDecimal foodSales,
      BigDecimal discount,
      BigDecimal loyaltyDiscount,
      int promoOrders,
      int cancelledOrders,
      BigDecimal cancelledAmount,
      BigDecimal refunded,
      int cateringOrders,
      BigDecimal cateringSales,
      int readyOrders,
      BigDecimal readySeconds) {

    /** No orders. */
    public static final Sums NONE =
        new Sums(
            0,
            BigDecimal.ZERO,
            BigDecimal.ZERO,
            BigDecimal.ZERO,
            BigDecimal.ZERO,
            0,
            0,
            BigDecimal.ZERO,
            BigDecimal.ZERO,
            0,
            BigDecimal.ZERO,
            0,
            BigDecimal.ZERO);

    /**
     * These orders and more.
     *
     * @param more the others
     * @return both together
     */
    public Sums plus(Sums more) {
      return new Sums(
          orders + more.orders,
          sales.add(more.sales),
          foodSales.add(more.foodSales),
          discount.add(more.discount),
          loyaltyDiscount.add(more.loyaltyDiscount),
          promoOrders + more.promoOrders,
          cancelledOrders + more.cancelledOrders,
          cancelledAmount.add(more.cancelledAmount),
          refunded.add(more.refunded),
          cateringOrders + more.cateringOrders,
          cateringSales.add(more.cateringSales),
          readyOrders + more.readyOrders,
          readySeconds.add(more.readySeconds));
    }
  }

  /**
   * What was sold of one menu item under one name.
   *
   * @param currency the orders' currency code
   * @param menuItemId the item, or {@code null} for one that staff named and priced themselves
   * @param name the name on the orders
   * @param lastSold when it was last ordered under that name
   * @param sold how many
   * @param foodSales what they came to after discounts, before tax
   */
  public record ItemRow(
      String currency,
      @Nullable UUID menuItemId,
      String name,
      Instant lastSold,
      int sold,
      BigDecimal foodSales) {}
}
