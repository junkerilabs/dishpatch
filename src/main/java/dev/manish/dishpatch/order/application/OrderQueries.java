package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderView;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderStatusChange;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.order.infrastructure.OrderSearch;
import dev.manish.dishpatch.order.infrastructure.OrderStatusChangeRepository;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads orders for staff and customers (KAN-97): a page of the list, newest first, and one order
 * with its lines and status history. Customers see only their own orders and staff only those at
 * their locations (BR-007); an order out of reach reads as not found.
 */
@Service
public class OrderQueries {

  /** The most status changes one order shows; an order moves through a handful. */
  static final int MAX_HISTORY = 50;

  private final OrderRepository orders;
  private final OrderStatusChangeRepository history;

  /**
   * Creates the service.
   *
   * @param orders reads orders
   * @param history reads each order's status changes
   */
  OrderQueries(OrderRepository orders, OrderStatusChangeRepository history) {
    this.orders = orders;
    this.history = history;
  }

  /**
   * One page of the orders the caller may see, newest first.
   *
   * @param viewer who is asking
   * @param filter what to keep
   * @param after the last order of the previous page, or empty for the first page
   * @param size the most orders on the page
   * @return the page, with where the next one starts when there may be more
   * @throws DomainException with {@link
   *     dev.manish.dishpatch.shared.security.LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} when
   *     staff filter by a location they do not work at
   */
  @Transactional(readOnly = true)
  public OrderPage list(OrderViewer viewer, Filter filter, Optional<Position> after, int size) {
    boolean everyLocation;
    Set<UUID> locations;
    UUID customerId = null;
    switch (viewer) {
      case OrderViewer.Customer customer -> {
        everyLocation = true;
        locations = Set.of();
        customerId = customer.userId();
      }
      case OrderViewer.Staff staff -> {
        filter.locationId().ifPresent(staff.staff()::requireWorksAt);
        everyLocation = staff.staff().everyLocation();
        locations = staff.staff().locationIds();
      }
    }
    OrderSearch search =
        new OrderSearch(
            everyLocation,
            locations,
            customerId,
            filter.locationId().orElse(null),
            filter.status().orElse(null),
            filter.fulfillment().orElse(null),
            filter.placedFrom().orElse(null),
            filter.placedTo().orElse(null),
            filter.orderNumber().orElse(null),
            after.map(Position::placedAt).orElse(null),
            after.map(Position::id).orElse(null));
    List<Order> found = orders.search(search, Limit.of(size + 1));
    List<Summary> page = found.stream().limit(size).map(OrderQueries::summary).toList();
    Optional<Position> next =
        found.size() > size
            ? Optional.of(new Position(page.getLast().placedAt(), page.getLast().id()))
            : Optional.empty();
    return new OrderPage(page, next);
  }

  /**
   * One order with its lines, amounts, payment and status history.
   *
   * @param viewer who is asking
   * @param orderId the order
   * @return the order
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND} when there is no such order
   *     or the caller may not see it
   */
  @Transactional(readOnly = true)
  public Detail detail(OrderViewer viewer, UUID orderId) {
    Order order =
        orders.findById(orderId).filter(viewer::maySee).orElseThrow(OrderQueries::notFound);
    return detailOf(order);
  }

  /**
   * An order the caller may see, with its status history.
   *
   * @param order the order, with its lines
   * @return the order's detail
   */
  Detail detailOf(Order order) {
    // Read newest first so the limit drops the oldest entries, then show them oldest first.
    List<StatusChange> changes =
        history
            .findByOrderIdOrderByChangedAtDescIdDesc(order.getId(), Limit.of(MAX_HISTORY))
            .reversed()
            .stream()
            .map(OrderQueries::change)
            .toList();
    return new Detail(OrderViews.view(order), order.getFulfillment(), order.getVersion(), changes);
  }

  /**
   * The answer for an order that does not exist or that the caller may not see.
   *
   * @return the exception to throw
   */
  static DomainException notFound() {
    return new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order");
  }

  private static Summary summary(Order order) {
    OrderView view = OrderViews.view(order);
    return new Summary(
        order.getId(),
        order.getLocationId(),
        order.getOrderNumber(),
        order.getStatus(),
        order.getFulfillment(),
        view.payment(),
        order.getTotal(),
        view.guest().map(OrderView.Guest::name),
        order.getPlacedAt(),
        order.getRequestedTime());
  }

  private static StatusChange change(OrderStatusChange change) {
    return new StatusChange(
        change.getFromStatus(),
        change.getToStatus(),
        change.getChangedBy(),
        change.getReason(),
        change.getChangedAt());
  }

  /**
   * What the list keeps. Empty means no filter.
   *
   * @param locationId only this location
   * @param status only this status
   * @param fulfillment only pickup or delivery
   * @param placedFrom only orders placed at or after this
   * @param placedTo only orders placed before this
   * @param orderNumber only the order with this number
   */
  public record Filter(
      Optional<UUID> locationId,
      Optional<OrderStatus> status,
      Optional<Fulfillment> fulfillment,
      Optional<Instant> placedFrom,
      Optional<Instant> placedTo,
      Optional<String> orderNumber) {

    /** Checks the parts are present. */
    public Filter {
      Objects.requireNonNull(locationId, "locationId");
      Objects.requireNonNull(status, "status");
      Objects.requireNonNull(fulfillment, "fulfillment");
      Objects.requireNonNull(placedFrom, "placedFrom");
      Objects.requireNonNull(placedTo, "placedTo");
      Objects.requireNonNull(orderNumber, "orderNumber");
    }
  }

  /**
   * Where a page ends: the last order it showed.
   *
   * @param placedAt when that order was placed
   * @param id its id
   */
  public record Position(Instant placedAt, UUID id) {

    /** Checks the parts are present. */
    public Position {
      Objects.requireNonNull(placedAt, "placedAt");
      Objects.requireNonNull(id, "id");
    }
  }

  /**
   * One page of orders.
   *
   * @param orders the orders, newest first
   * @param next where the next page starts, or empty when this is the last
   */
  public record OrderPage(List<Summary> orders, Optional<Position> next) {}

  /**
   * One order in a list.
   *
   * @param id the order
   * @param locationId its location
   * @param orderNumber the number staff and the customer see
   * @param status where it stands
   * @param fulfillment pickup or delivery
   * @param payment where its payment stands
   * @param total what the customer pays
   * @param guestName the guest's name, empty for a signed-in customer
   * @param placedAt when it was placed
   * @param requestedTime the later time the customer asked for, empty for as soon as possible
   */
  public record Summary(
      UUID id,
      UUID locationId,
      String orderNumber,
      OrderStatus status,
      Fulfillment fulfillment,
      OrderView.Payment payment,
      Money total,
      Optional<String> guestName,
      Instant placedAt,
      Optional<Instant> requestedTime) {}

  /**
   * One order in full.
   *
   * @param order the lines, amounts and payment as stored when it was placed
   * @param fulfillment pickup or delivery
   * @param version the version for a conditional status change
   * @param history its status changes, oldest first
   */
  public record Detail(
      OrderView order, Fulfillment fulfillment, long version, List<StatusChange> history) {}

  /**
   * One status change.
   *
   * @param from the status before, empty when the order was placed
   * @param to the status after
   * @param changedBy who changed it, empty for the system or the customer placing it
   * @param reason why, when given
   * @param changedAt when
   */
  public record StatusChange(
      Optional<OrderStatus> from,
      OrderStatus to,
      Optional<UUID> changedBy,
      Optional<String> reason,
      Instant changedAt) {}
}
