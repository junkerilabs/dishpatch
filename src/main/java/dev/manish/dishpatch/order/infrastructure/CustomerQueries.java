package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.domain.OrderingCustomer;
import dev.manish.dishpatch.order.domain.OrderingCustomer.Favorite;
import dev.manish.dishpatch.order.domain.OrderingCustomer.LastAddress;
import dev.manish.dishpatch.order.domain.OrderingCustomer.RecentOrder;
import dev.manish.dishpatch.order.domain.OrderingCustomer.SegmentCounts;
import dev.manish.dishpatch.order.domain.TillCustomer;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient.StatementSpec;
import org.springframework.stereotype.Repository;

/**
 * Reads who ordered at some locations, from their orders (KAN-318). People are told apart by email:
 * an account's, or the one a guest gave, so someone who ordered as a guest and opened an account
 * later is one customer. Accounts and rewards members come from the identity and loyalty modules'
 * published views.
 *
 * <p>Only sales count, by the same rule as {@link OrderAnalyticsQueries}: not cancelled, and paid
 * if paid by card.
 *
 * <p>Known shortcut: a page adds up every order at the locations. A restaurant with millions of
 * orders needs the summary tables of KAN-186 instead.
 */
@Repository
public class CustomerQueries {

  private static final int EXPORT_FETCH_SIZE = 500;

  /**
   * Each customer's orders added up; {@code %s} narrows the orders read. An order that staff took
   * without an email is nobody's here (KAN-367).
   */
  private static final String CUSTOMERS =
      """
      SELECT s.email,
             COUNT(*) AS orders,
             SUM(CASE WHEN s.currency = :currency THEN 1 ELSE 0 END) AS paid_orders,
             SUM(CASE WHEN s.currency = :currency THEN s.total - s.refunded_amount ELSE 0 END)
                 AS spent,
             SUM(CASE WHEN s.placed_at >= :regularSince THEN 1 ELSE 0 END) AS lately,
             MIN(s.placed_at) AS first_order_at,
             MAX(s.placed_at) AS last_order_at
        FROM (SELECT COALESCE(o.guest_email, u.email) AS email,
                     o.currency,
                     o.total,
                     o.refunded_amount,
                     o.placed_at
                FROM orders o
                LEFT JOIN identity_user_directory u
                  ON u.tenant_id = o.tenant_id
                 AND u.user_id = o.customer_id
               WHERE o.tenant_id = :tenantId
                 AND o.location_id IN (:locationIds)
                 AND o.status <> 'CANCELLED'
                 AND NOT (o.payment_method = 'ONLINE' AND o.payment_status IN ('PENDING', 'FAILED'))
                 %s) AS s
       WHERE s.email IS NOT NULL
       GROUP BY s.email
      """;

  /** Keeps to one customer's orders, so that opening one does not add up everyone's. */
  private static final String OF_ONE_CUSTOMER =
      """
      AND (o.guest_email = :email
           OR o.customer_id IN (SELECT a.user_id
                                  FROM identity_user_directory a
                                 WHERE a.tenant_id = :tenantId
                                   AND a.email = :email))
      """;

  /** Keeps to the orders with one phone number, for a caller who may never have given an email. */
  private static final String OF_ONE_PHONE = "AND o.guest_phone = :phone";

  /** Keeps to the orders of someone who gave staff a phone number and no email, as callers do. */
  private static final String OF_ONE_CALLER =
      """
      AND o.guest_phone = :phone
      AND o.guest_email IS NULL
      AND o.customer_id IS NULL
      AND o.payment_method <> 'ELSEWHERE'
      """;

  private static final String MATCHES_SEARCH =
      """
      (c.email LIKE :emailPattern ESCAPE '\\'
       OR EXISTS (SELECT 1
                    FROM identity_user_directory a
                   WHERE a.tenant_id = :tenantId
                     AND a.email = c.email
                     AND lower(a.name) LIKE :pattern ESCAPE '\\')
       OR EXISTS (SELECT 1
                    FROM orders g
                   WHERE g.tenant_id = :tenantId
                     AND g.guest_email = c.email
                     AND g.location_id IN (:locationIds)
                     AND (lower(g.guest_name) LIKE :pattern ESCAPE '\\'
                          OR g.guest_phone LIKE :phonePattern)))
      """;

  /** Who each customer is: their account, and what they gave with their latest guest order. */
  private static final String WITH_CONTACT =
      """
      SELECT c.*,
             a.user_id,
             COALESCE(a.name, g.guest_name) AS name,
             g.guest_phone AS phone,
             (SELECT f.id
                FROM orders f
               WHERE f.tenant_id = :tenantId
                 AND f.location_id IN (:locationIds)
                 AND f.placed_at = c.first_order_at
                 AND (f.guest_email = c.email OR f.customer_id = a.user_id)
               ORDER BY f.id
               FETCH FIRST 1 ROW ONLY) AS id
        FROM (%s) AS c
        LEFT JOIN identity_user_directory a
          ON a.tenant_id = :tenantId
         AND a.email = c.email
        LEFT JOIN orders g
          ON g.tenant_id = :tenantId
         AND g.id = (SELECT l.id
                       FROM orders l
                      WHERE l.tenant_id = :tenantId
                        AND l.guest_email = c.email
                        AND l.location_id IN (:locationIds)
                      ORDER BY l.placed_at DESC, l.id DESC
                      FETCH FIRST 1 ROW ONLY)
      """;

  private static final String IS_MEMBER =
      """
      EXISTS (SELECT 1
                FROM loyalty_member_directory m
                JOIN identity_user_directory a
                  ON a.tenant_id = m.tenant_id
                 AND a.user_id = m.user_id
               WHERE m.tenant_id = :tenantId
                 AND a.email = c.email)
      """;

  private static final String IN_ORDER =
      """
      ORDER BY CASE WHEN :sort = 'SPENT' THEN c.spent END DESC,
               CASE WHEN :sort = 'ORDERS' THEN c.orders END DESC,
               c.last_order_at DESC,
               c.email
      """;

  static final String LIST =
      WITH_CONTACT
          .formatted(
              """
              SELECT c.*
                FROM (%s) AS c
               WHERE (:segment = 'ALL'
                      OR (:segment = 'NEW_THIS_MONTH' AND c.first_order_at >= :monthStart)
                      OR (:segment = 'REGULARS' AND c.lately >= :regularOrders)
                      OR (:segment = 'NOT_SEEN_LATELY' AND c.last_order_at < :notSeenSince)
                      OR (:segment = 'MEMBERS' AND %s))
                 AND %s
               %s
              OFFSET :skip ROWS FETCH FIRST :limit ROWS ONLY
              """
                  .formatted(CUSTOMERS.formatted(""), IS_MEMBER, MATCHES_SEARCH, IN_ORDER))
          .concat(IN_ORDER);

  static final String COUNTS =
      """
      SELECT COUNT(*) AS everyone,
             COALESCE(SUM(CASE WHEN c.first_order_at >= :monthStart THEN 1 ELSE 0 END), 0)
                 AS new_this_month,
             COALESCE(SUM(CASE WHEN c.lately >= :regularOrders THEN 1 ELSE 0 END), 0) AS regulars,
             COALESCE(SUM(CASE WHEN c.last_order_at < :notSeenSince THEN 1 ELSE 0 END), 0)
                 AS not_seen_lately,
             COALESCE(SUM(CASE WHEN %s THEN 1 ELSE 0 END), 0) AS members
        FROM (%s) AS c
       WHERE %s
      """
          .formatted(IS_MEMBER, CUSTOMERS.formatted(""), MATCHES_SEARCH);

  static final String ONE = WITH_CONTACT.formatted(CUSTOMERS.formatted(OF_ONE_CUSTOMER));

  /**
   * Orders of people who gave staff a phone number and no email. Those of a marketplace are left
   * out: the number is often the service's own.
   */
  private static final String PHONED =
      """
          o.tenant_id = :tenantId
      AND o.location_id = :locationId
      AND o.guest_email IS NULL
      AND o.customer_id IS NULL
      AND o.guest_phone IS NOT NULL
      AND o.status <> 'CANCELLED'
      AND o.payment_method <> 'ELSEWHERE'
      """;

  /** One row for each number: their first order, and the name they gave last. */
  static final String CALLERS =
      """
      SELECT c.id, c.guest_phone AS phone, n.guest_name AS name, c.last_order_at
        FROM (SELECT o.guest_phone,
                     (array_agg(o.id ORDER BY o.placed_at, o.id))[1] AS id,
                     MAX(o.placed_at) AS last_order_at
                FROM orders o
               WHERE %1$s
               GROUP BY o.guest_phone
              HAVING o.guest_phone LIKE :phonePattern
                  OR bool_or(lower(o.guest_name) LIKE :pattern ESCAPE '\\')) AS c
        LEFT JOIN LATERAL (SELECT o.guest_name
                             FROM orders o
                            WHERE %1$s
                              AND o.guest_phone = c.guest_phone
                              AND o.guest_name IS NOT NULL
                            ORDER BY o.placed_at DESC, o.id DESC
                            FETCH FIRST 1 ROW ONLY) AS n ON TRUE
       ORDER BY c.last_order_at DESC, c.guest_phone
       FETCH FIRST :limit ROWS ONLY
      """
          .formatted(PHONED);

  private static final String PHONE_OF_ORDER =
      "SELECT o.guest_phone FROM orders o WHERE %s AND o.id = :orderId".formatted(PHONED);

  private static final String EMAIL_OF_ORDER =
      """
      SELECT COALESCE(o.guest_email, u.email)
        FROM orders o
        LEFT JOIN identity_user_directory u
          ON u.tenant_id = o.tenant_id
         AND u.user_id = o.customer_id
       WHERE o.tenant_id = :tenantId
         AND o.id = :orderId
         AND o.location_id IN (:locationIds)
      """;

  private static final String FAVORITES =
      """
      SELECT i.menu_item_id, MAX(i.item_name) AS name, SUM(i.quantity) AS ordered
        FROM orders o
        JOIN order_items i
          ON i.tenant_id = o.tenant_id
         AND i.order_id = o.id
         AND i.menu_item_id IS NOT NULL
         AND coalesce(i.change, '') <> 'REMOVED'
       WHERE o.tenant_id = :tenantId
         AND o.location_id IN (:locationIds)
         AND o.status <> 'CANCELLED'
         AND NOT (o.payment_method = 'ONLINE' AND o.payment_status IN ('PENDING', 'FAILED'))
         %s
       GROUP BY i.menu_item_id
       ORDER BY ordered DESC, name
       FETCH FIRST :limit ROWS ONLY
      """;

  private static final String RECENT =
      """
      SELECT o.id, o.order_number, o.location_id, o.status, o.fulfillment, o.placed_at, o.total,
             o.refunded_amount, o.currency
        FROM orders o
       WHERE o.tenant_id = :tenantId
         AND o.location_id IN (:locationIds)
         AND NOT (o.payment_method = 'ONLINE' AND o.payment_status IN ('PENDING', 'FAILED'))
         %s
       ORDER BY o.placed_at DESC, o.id DESC
       FETCH FIRST :limit ROWS ONLY
      """;

  /** The latest orders that a guest would want again; {@code %s} keeps to one customer's. */
  private static final String TO_REPEAT =
      """
      SELECT o.id
        FROM orders o
       WHERE o.tenant_id = :tenantId
         AND o.location_id IN (:locationIds)
         AND o.status <> 'CANCELLED'
         AND NOT (o.payment_method = 'ONLINE' AND o.payment_status IN ('PENDING', 'FAILED'))
         %s
       ORDER BY o.placed_at DESC, o.id DESC
       FETCH FIRST :limit ROWS ONLY
      """;

  /** Where the latest delivery went; {@code %s} keeps to one customer's. */
  private static final String LAST_ADDRESS =
      """
      SELECT o.delivery_line1, o.delivery_line2, o.delivery_city, o.delivery_region,
             o.delivery_postal_code, o.delivery_country_code
        FROM orders o
       WHERE o.tenant_id = :tenantId
         AND o.location_id IN (:locationIds)
         AND o.fulfillment = 'DELIVERY'
         AND o.status <> 'CANCELLED'
         %s
       ORDER BY o.placed_at DESC, o.id DESC
       FETCH FIRST 1 ROW ONLY
      """;

  static final String ACCOUNTS =
      """
      SELECT a.user_id
        FROM identity_user_directory a
       WHERE a.tenant_id = :tenantId
         AND (lower(a.name) LIKE :pattern ESCAPE '\\'
              OR a.email LIKE :emailPattern ESCAPE '\\')
         AND EXISTS (SELECT 1
                       FROM orders o
                      WHERE o.tenant_id = :tenantId
                        AND o.customer_id = a.user_id)
       ORDER BY a.user_id DESC
       FETCH FIRST :limit ROWS ONLY
      """;

  static final String BUSIEST_LOCATION =
      """
      SELECT o.location_id, o.currency
        FROM orders o
       WHERE o.tenant_id = :tenantId
         AND o.location_id IN (:locationIds)
       GROUP BY o.location_id, o.currency
       ORDER BY COUNT(*) DESC, o.location_id
       FETCH FIRST 1 ROW ONLY
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the queries.
   *
   * @param jdbc runs SQL in the bound tenant
   */
  public CustomerQueries(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The location with the most orders in one currency, and that currency. A location sells in one
   * currency at a time, so it has a second one only if that was ever changed.
   *
   * @param locationIds the locations to look at, at least one
   * @return the location, or empty when none had an order
   */
  public Optional<BusiestLocation> busiest(Collection<UUID> locationIds) {
    return jdbc.sql(BUSIEST_LOCATION)
        .param("locationIds", locationIds)
        .query((row, number) ->
            new BusiestLocation(
                row.getObject("location_id", UUID.class), row.getString("currency")))
        .optional();
  }

  /**
   * The accounts that ordered and whose name or email matches, the newest first.
   *
   * @param pattern finds the lower-case name
   * @param emailPattern finds the email
   * @param limit the most to return
   * @return the accounts' user ids
   */
  @BoundedResult("at most the limit asked for")
  public List<UUID> accounts(String pattern, String emailPattern, int limit) {
    return jdbc.sql(ACCOUNTS)
        .param("pattern", pattern)
        .param("emailPattern", emailPattern)
        .param("limit", limit)
        .query(UUID.class)
        .list();
  }

  /**
   * One page of customers.
   *
   * @param search the locations, segment, text and order
   * @param skip how many customers to pass over
   * @param limit the most to return
   * @return the customers
   */
  @BoundedResult("at most the page size asked for")
  public List<OrderingCustomer> page(CustomerSearch search, long skip, int limit) {
    return list(search, skip, limit).query(CustomerQueries::customer).list();
  }

  /**
   * Hands the customers to a consumer one by one, for an export.
   *
   * @param search the locations, segment, text and order
   * @param limit the most customers
   * @param rows takes each customer
   */
  public void each(CustomerSearch search, int limit, Consumer<OrderingCustomer> rows) {
    list(search, 0, limit)
        .withFetchSize(EXPORT_FETCH_SIZE)
        .query((RowCallbackHandler) row -> rows.accept(customer(row, 0)));
  }

  /**
   * How many customers each segment has among those the search text finds.
   *
   * @param search the locations and text; its segment is not used
   * @return the counts
   */
  public SegmentCounts counts(CustomerSearch search) {
    return people(COUNTS, search)
        .query((row, number) ->
            new SegmentCounts(
                row.getLong("everyone"),
                row.getLong("new_this_month"),
                row.getLong("regulars"),
                row.getLong("not_seen_lately"),
                row.getLong("members")))
        .single();
  }

  /**
   * The email of the customer who placed an order.
   *
   * @param orderId the order
   * @param locationIds the locations it may be from, at least one
   * @return the email, or empty when none of the locations has the order, or it has no email
   */
  public Optional<String> emailOf(UUID orderId, Collection<UUID> locationIds) {
    return jdbc.sql(EMAIL_OF_ORDER)
        .param("orderId", orderId)
        .param("locationIds", locationIds)
        .query(String.class)
        .optional();
  }

  /**
   * The people who gave a phone number and no email, as callers do, the latest to order first.
   *
   * @param locationId the location they ordered at
   * @param pattern finds the lower-case name
   * @param phonePattern finds the phone number, or an empty text for none
   * @param limit the most to return
   * @return them, each with their first order's id
   */
  @BoundedResult("at most the limit asked for")
  public List<TillCustomer> callers(
      UUID locationId, String pattern, String phonePattern, int limit) {
    return jdbc.sql(CALLERS)
        .param("locationId", locationId)
        .param("pattern", pattern)
        .param("phonePattern", phonePattern)
        .param("limit", limit)
        .query((row, number) ->
            new TillCustomer(
                row.getObject("id", UUID.class),
                Optional.ofNullable(row.getString("name")),
                Optional.empty(),
                Optional.of(row.getString("phone")),
                row.getTimestamp("last_order_at").toInstant()))
        .list();
  }

  /**
   * The phone number of someone {@link #callers} finds.
   *
   * @param orderId an order of theirs
   * @param locationId its location
   * @return the number, or empty when the order is not such a person's
   */
  public Optional<String> phoneOf(UUID orderId, UUID locationId) {
    return jdbc.sql(PHONE_OF_ORDER)
        .param("orderId", orderId)
        .param("locationId", locationId)
        .query(String.class)
        .optional();
  }

  /**
   * One customer.
   *
   * @param email their email
   * @param scope the locations and currency
   * @param regularSince from when orders count towards being a regular
   * @return the customer, or empty when no order of theirs counts as a sale
   */
  public Optional<OrderingCustomer> one(String email, Scope scope, Instant regularSince) {
    return jdbc.sql(ONE)
        .param("locationIds", scope.locationIds())
        .param("currency", scope.currency())
        .param("regularSince", Timestamp.from(regularSince))
        .param("email", email)
        .query(CustomerQueries::customer)
        .optional();
  }

  /**
   * What a customer orders most.
   *
   * @param email their email
   * @param locationIds the locations to look at
   * @param limit the most items
   * @return the items, most ordered first
   */
  @BoundedResult("at most the limit asked for")
  public List<Favorite> favorites(String email, Collection<UUID> locationIds, int limit) {
    return ofCustomer(FAVORITES.formatted(OF_ONE_CUSTOMER), email, locationIds)
        .param("limit", limit)
        .query(CustomerQueries::favorite)
        .list();
  }

  /**
   * A customer's latest orders, cancelled ones too.
   *
   * @param email their email
   * @param locationIds the locations to look at
   * @param limit the most orders
   * @return the orders, newest first
   */
  @BoundedResult("at most the limit asked for")
  public List<RecentOrder> recent(String email, Collection<UUID> locationIds, int limit) {
    return ofCustomer(RECENT.formatted(OF_ONE_CUSTOMER), email, locationIds)
        .param("limit", limit)
        .query(CustomerQueries::recentOrder)
        .list();
  }

  /**
   * What is ordered most with a phone number.
   *
   * @param phone the number
   * @param locationId the location to look at
   * @param limit the most items
   * @return the items, most ordered first
   */
  @BoundedResult("at most the limit asked for")
  public List<Favorite> favoritesOfPhone(String phone, UUID locationId, int limit) {
    return ofPhone(FAVORITES, phone, locationId, limit).query(CustomerQueries::favorite).list();
  }

  /**
   * The latest orders with a phone number, cancelled ones too.
   *
   * @param phone the number
   * @param locationId the location to look at
   * @param limit the most orders
   * @return the orders, newest first
   */
  @BoundedResult("at most the limit asked for")
  public List<RecentOrder> recentOfPhone(String phone, UUID locationId, int limit) {
    return ofPhone(RECENT, phone, locationId, limit).query(CustomerQueries::recentOrder).list();
  }

  /**
   * Where a customer's latest delivery went.
   *
   * @param email their email
   * @param locationIds the locations to look at
   * @return the address, or empty when nothing was delivered
   */
  public Optional<LastAddress> lastAddress(String email, Collection<UUID> locationIds) {
    return address(ofCustomer(LAST_ADDRESS.formatted(OF_ONE_CUSTOMER), email, locationIds));
  }

  /**
   * Where the latest delivery went of someone {@link #callers} finds.
   *
   * @param phone their phone number
   * @param locationId the location to look at
   * @return the address, or empty when nothing was delivered
   */
  public Optional<LastAddress> lastAddressOfCaller(String phone, UUID locationId) {
    return address(ofCaller(LAST_ADDRESS.formatted(OF_ONE_CALLER), phone, locationId));
  }

  /**
   * A customer's latest orders, without cancelled and unpaid ones.
   *
   * @param email their email
   * @param locationIds the locations to look at
   * @param limit the most orders
   * @return the orders' ids, newest first
   */
  @BoundedResult("at most the limit asked for")
  public List<UUID> toRepeat(String email, Collection<UUID> locationIds, int limit) {
    return ofCustomer(TO_REPEAT.formatted(OF_ONE_CUSTOMER), email, locationIds)
        .param("limit", limit)
        .query(UUID.class)
        .list();
  }

  /**
   * The latest orders of someone {@link #callers} finds, without cancelled ones.
   *
   * @param phone their phone number
   * @param locationId the location to look at
   * @param limit the most orders
   * @return the orders' ids, newest first
   */
  @BoundedResult("at most the limit asked for")
  public List<UUID> toRepeatOfCaller(String phone, UUID locationId, int limit) {
    return ofCaller(TO_REPEAT.formatted(OF_ONE_CALLER), phone, locationId)
        .param("limit", limit)
        .query(UUID.class)
        .list();
  }

  private StatementSpec ofCaller(String sql, String phone, UUID locationId) {
    return jdbc.sql(sql).param("phone", phone).param("locationIds", List.of(locationId));
  }

  private static Optional<LastAddress> address(StatementSpec statement) {
    return statement
        .query((row, number) ->
            new LastAddress(
                row.getString("delivery_line1"),
                row.getString("delivery_line2"),
                row.getString("delivery_city"),
                row.getString("delivery_region"),
                row.getString("delivery_postal_code"),
                row.getString("delivery_country_code")))
        .optional();
  }

  private StatementSpec ofCustomer(String sql, String email, Collection<UUID> locationIds) {
    return jdbc.sql(sql).param("email", email).param("locationIds", locationIds);
  }

  private StatementSpec ofPhone(String sql, String phone, UUID locationId, int limit) {
    return jdbc.sql(sql.formatted(OF_ONE_PHONE))
        .param("phone", phone)
        .param("locationIds", List.of(locationId))
        .param("limit", limit);
  }

  private static Favorite favorite(ResultSet row, int number) throws SQLException {
    return new Favorite(
        row.getObject("menu_item_id", UUID.class), row.getString("name"), row.getInt("ordered"));
  }

  private static RecentOrder recentOrder(ResultSet row, int number) throws SQLException {
    return new RecentOrder(
        row.getObject("id", UUID.class),
        row.getString("order_number"),
        row.getObject("location_id", UUID.class),
        OrderStatus.valueOf(row.getString("status")),
        Fulfillment.valueOf(row.getString("fulfillment")),
        row.getTimestamp("placed_at").toInstant(),
        row.getBigDecimal("total"),
        row.getBigDecimal("refunded_amount"),
        row.getString("currency"));
  }

  private StatementSpec list(CustomerSearch search, long skip, int limit) {
    return people(LIST, search)
        .param("segment", search.segment())
        .param("sort", search.sort())
        .param("skip", skip)
        .param("limit", limit);
  }

  private StatementSpec people(String sql, CustomerSearch search) {
    return jdbc.sql(sql)
        .param("locationIds", search.scope().locationIds())
        .param("currency", search.scope().currency())
        .param("pattern", search.pattern())
        .param("emailPattern", search.emailPattern())
        .param("phonePattern", search.phonePattern())
        .param("monthStart", Timestamp.from(search.monthStart()))
        .param("regularSince", Timestamp.from(search.regularSince()))
        .param("regularOrders", search.regularOrders())
        .param("notSeenSince", Timestamp.from(search.notSeenSince()));
  }

  private static OrderingCustomer customer(ResultSet row, int number) throws SQLException {
    return new OrderingCustomer(
        row.getObject("id", UUID.class),
        Optional.ofNullable(row.getObject("user_id", UUID.class)),
        row.getString("name"),
        row.getString("email"),
        Optional.ofNullable(row.getString("phone")),
        row.getInt("orders"),
        row.getInt("paid_orders"),
        row.getBigDecimal("spent"),
        row.getTimestamp("first_order_at").toInstant(),
        row.getTimestamp("last_order_at").toInstant());
  }

  /**
   * The location with the most orders.
   *
   * @param locationId the location
   * @param currency the currency of most of its orders
   */
  public record BusiestLocation(UUID locationId, String currency) {}

  /**
   * Which orders count and how money is added up.
   *
   * @param locationIds the locations, at least one
   * @param currency only orders in this currency add to what a customer spent
   */
  public record Scope(Collection<UUID> locationIds, String currency) {}

  /**
   * Which customers to find.
   *
   * @param scope the locations and currency
   * @param segment {@code ALL}, {@code NEW_THIS_MONTH}, {@code REGULARS}, {@code NOT_SEEN_LATELY}
   *     or {@code MEMBERS}
   * @param pattern a {@code LIKE} pattern for the lower-case name, {@code \} escaping
   * @param emailPattern a {@code LIKE} pattern for the lower-case email, {@code \} escaping
   * @param phonePattern a {@code LIKE} pattern for the phone number, or an empty text for none
   * @param monthStart from when a first order makes a customer new
   * @param regularSince from when orders count towards being a regular
   * @param regularOrders how many orders since then make a regular
   * @param notSeenSince before when a last order means a customer has not been seen lately
   * @param sort {@code LAST_ORDER}, {@code SPENT} or {@code ORDERS}, each largest or latest first
   */
  public record CustomerSearch(
      Scope scope,
      String segment,
      String pattern,
      String emailPattern,
      String phonePattern,
      Instant monthStart,
      Instant regularSince,
      int regularOrders,
      Instant notSeenSince,
      String sort) {}
}
