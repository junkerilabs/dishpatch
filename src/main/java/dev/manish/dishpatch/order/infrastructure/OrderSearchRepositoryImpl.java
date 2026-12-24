package dev.manish.dishpatch.order.infrastructure;

import dev.manish.dishpatch.order.domain.Order;
import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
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
    List<Predicate> where = new ArrayList<>();
    if (!search.everyLocation()) {
      where.add(order.get("locationId").in(search.locationIds()));
    }
    whereEqual(cb, where, order.get("customerId"), search.customerId());
    whereEqual(cb, where, order.get("locationId"), search.locationId());
    if (!search.statuses().isEmpty()) {
      where.add(order.get("status").in(search.statuses()));
    }
    whereEqual(cb, where, order.get("fulfillment"), search.fulfillment());
    whereEqual(cb, where, order.get("orderNumber"), search.orderNumber());
    Path<Instant> placedAt = order.get(PLACED_AT);
    if (search.placedFrom() != null) {
      where.add(cb.greaterThanOrEqualTo(placedAt, search.placedFrom()));
    }
    if (search.placedTo() != null) {
      where.add(cb.lessThan(placedAt, search.placedTo()));
    }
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

  private static void whereEqual(
      CriteriaBuilder cb, List<Predicate> where, Path<?> path, Object value) {
    if (value != null) {
      where.add(cb.equal(path, value));
    }
  }
}
