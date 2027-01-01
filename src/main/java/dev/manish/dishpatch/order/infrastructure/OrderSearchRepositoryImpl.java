package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.order.domain.PaymentStatus;
import dev.manish.dishpatch.order.infrastructure.OrderSearch.Text;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Limit;

/**
 * Builds the order list query with the JPA criteria API, adding a condition only for each filter
 * that is set, so Postgres plans each shape of the list on its own index. Spring Data finds this
 * class by its name and joins it to {@link OrderRepository}.
 */
class OrderSearchRepositoryImpl implements OrderSearchRepository {

  private static final String PLACED_AT = "placedAt";
  private static final String ID = "id";
  private static final String STATUS = "status";
  private static final String ORDER_NUMBER = "orderNumber";
  private static final String CUSTOMER_ID = "customerId";
  private static final char ESCAPE = '\\';

  private final EntityManager entityManager;

  /**
   * Creates the query.
   *
   * @param entityManager runs it in the caller's session, filtered to the bound tenant
   */
  OrderSearchRepositoryImpl(EntityManager entityManager) {
    this.entityManager = entityManager;
  }

  @Override
  public List<Order> search(OrderSearch search, Limit limit) {
    CriteriaBuilder cb = entityManager.getCriteriaBuilder();
    CriteriaQuery<Order> query = cb.createQuery(Order.class);
    Root<Order> order = query.from(Order.class);
    List<Predicate> where = scope(cb, order, search);
    if (!search.statuses().isEmpty()) {
      where.add(order.get(STATUS).in(search.statuses()));
    }
    Path<Instant> placedAt = order.get(PLACED_AT);
    if (search.afterPlacedAt() != null) {
      Path<UUID> id = order.get(ID);
      where.add(
          cb.or(
              cb.lessThan(placedAt, search.afterPlacedAt()),
              cb.and(
                  cb.equal(placedAt, search.afterPlacedAt()), cb.lessThan(id, search.afterId()))));
    }
    query
        .select(order)
        .where(where.toArray(Predicate[]::new))
        .orderBy(cb.desc(placedAt), cb.desc(order.get(ID)));
    return entityManager.createQuery(query).setMaxResults(limit.max()).getResultList();
  }

  @Override
  public Map<OrderStatus, Long> countByStatus(OrderSearch search) {
    CriteriaBuilder cb = entityManager.getCriteriaBuilder();
    CriteriaQuery<Tuple> query = cb.createTupleQuery();
    Root<Order> order = query.from(Order.class);
    Path<OrderStatus> status = order.get(STATUS);
    Expression<Long> count = cb.count(order);
    query
        .select(cb.tuple(status, count))
        .where(scope(cb, order, search).toArray(Predicate[]::new))
        .groupBy(status);
    Map<OrderStatus, Long> counts = new EnumMap<>(OrderStatus.class);
    entityManager
        .createQuery(query)
        .getResultList()
        .forEach(row -> counts.put(row.get(status), row.get(count)));
    return counts;
  }

  /** What a list and its counts share: every filter but the statuses and the cursor. */
  private static List<Predicate> scope(CriteriaBuilder cb, Root<Order> order, OrderSearch search) {
    List<Predicate> where = new ArrayList<>();
    if (!search.everyLocation()) {
      where.add(order.get("locationId").in(search.locationIds()));
    }
    whereEqual(cb, where, order.get(CUSTOMER_ID), search.customerId());
    whereEqual(cb, where, order.get("locationId"), search.locationId());
    whereEqual(cb, where, order.get("fulfillment"), search.fulfillment());
    whereEqual(cb, where, order.get("channel"), search.channel());
    whereEqual(cb, where, order.get(ORDER_NUMBER), search.orderNumber());
    Path<Instant> placedAt = order.get(PLACED_AT);
    if (search.placedFrom() != null) {
      where.add(cb.greaterThanOrEqualTo(placedAt, search.placedFrom()));
    }
    if (search.placedTo() != null) {
      where.add(cb.lessThan(placedAt, search.placedTo()));
    }
    if (search.unpaid()) {
      // The same orders as Order.isPayableAtTill.
      where.add(cb.notEqual(order.get("paymentMethod"), PaymentMethod.ONLINE));
      where.add(order.get("paymentStatus").in(PaymentStatus.PENDING, PaymentStatus.FAILED));
      where.add(cb.notEqual(order.get(STATUS), OrderStatus.CANCELLED));
      where.add(cb.greaterThan(order.get("total"), BigDecimal.ZERO));
    }
    if (search.text() != null) {
      where.add(matches(cb, order, search.text()));
    }
    return where;
  }

  private static Predicate matches(CriteriaBuilder cb, Root<Order> order, Text text) {
    List<Predicate> any = new ArrayList<>();
    any.add(cb.like(cb.lower(order.get(ORDER_NUMBER)), text.pattern(), ESCAPE));
    any.add(cb.like(cb.lower(order.get("takenOffline").get("number")), text.pattern(), ESCAPE));
    any.add(cb.like(cb.lower(order.get("guestName")), text.pattern(), ESCAPE));
    any.add(cb.like(order.get("guestEmail"), text.emailPattern(), ESCAPE));
    if (!text.phonePattern().isEmpty()) {
      any.add(cb.like(order.get("guestPhone"), text.phonePattern(), ESCAPE));
    }
    if (!text.customerIds().isEmpty()) {
      any.add(order.get(CUSTOMER_ID).in(text.customerIds()));
    }
    return cb.or(any.toArray(Predicate[]::new));
  }

  private static void whereEqual(
      CriteriaBuilder cb, List<Predicate> where, Path<?> path, Object value) {
    if (value != null) {
      where.add(cb.equal(path, value));
    }
  }
}
