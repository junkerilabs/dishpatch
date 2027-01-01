package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.coupon.CouponUsage;
import dev.manish.dishpatch.loyalty.LoyaltyOrders;
import dev.manish.dishpatch.order.DeliveredOrders;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderPaid;
import dev.manish.dishpatch.order.OrderPaidAtTill;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderStatusChanged;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.OrderStatusChange;
import dev.manish.dishpatch.order.domain.OrderTransitions;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.order.domain.PaymentStatus;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.order.infrastructure.OrderStatusChangeRepository;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.ApprovedAction;
import dev.manish.dishpatch.shared.security.StaffApprovals;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Changes order statuses for staff, customers and the system. Each change checks who is asking, the
 * order's version and {@code OrderTransitions}, then writes the status history entry and publishes
 * {@link OrderStatusChanged} in the same transaction.
 *
 * <p>Two people changing one order at once cannot both win: a caller holding an older version gets
 * 412 from its {@code If-Match}, and of two requests that read the same version, the second to
 * commit fails Hibernate's version check and gets 409.
 */
@Service
public class OrderStatuses implements DeliveredOrders {

  /** What an order's history says when a kitchen screen, and no person, moved it. */
  static final String STARTED_ON_SCREEN = "Started on a kitchen screen.";

  static final String READY_ON_SCREEN = "Marked ready on a kitchen screen.";

  /** Why the system accepted an order, in its history. */
  static final String ACCEPTED_AUTOMATICALLY = "The location accepts orders automatically.";

  private static final Set<OrderStatus> HANDED_OVER =
      EnumSet.of(OrderStatus.PICKED_UP, OrderStatus.DELIVERED, OrderStatus.SERVED);

  private static final Clock CLOCK = Clock.systemUTC();

  private final OrderRepository orders;
  private final OrderStatusChangeRepository history;
  private final ApplicationEventPublisher events;
  private final LoyaltyOrders loyalty;
  private final CouponUsage coupons;
  private final StaffApprovals approvals;

  /**
   * Creates the service.
   *
   * @param orders reads and saves orders
   * @param history writes status history
   * @param events publishes the changes
   * @param loyalty earns, gives back and takes back the order's loyalty points as it changes
   * @param coupons keeps the order's coupon use or gives it back as it changes
   * @param approvals uses a manager's approval up (KAN-363)
   */
  OrderStatuses(
      OrderRepository orders,
      OrderStatusChangeRepository history,
      ApplicationEventPublisher events,
      LoyaltyOrders loyalty,
      CouponUsage coupons,
      StaffApprovals approvals) {
    this.orders = orders;
    this.history = history;
    this.events = events;
    this.loyalty = loyalty;
    this.coupons = coupons;
    this.approvals = approvals;
  }

  /**
   * Moves an order for a restaurant worker. Staff and managers act only at their own locations
   * (BR-007); an order elsewhere reads as not found, so its existence is not revealed.
   *
   * <p>Cancelling an order that was paid by card gives the customer's money back (KAN-253), so it
   * takes a manager or an owner, as asking for a refund does, or the approval of one (KAN-363).
   * Staff still cancel unpaid orders, and one paid in cash at a till once the cash went back.
   *
   * <p>An order that was taken at a till, or is handed over there, has to be paid first (KAN-375),
   * so its cash is always in a drawer that somebody counts. Other staff still record the payment by
   * handing the order over (KAN-403).
   *
   * @param orderId the order
   * @param to the status asked for
   * @param precondition the version the worker read
   * @param why the reason, and a manager's approval when the worker has one
   * @param staff who is asking and where they work
   * @return the order after the change
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     OrderErrorCode#ORDER_STATUS_NOT_ALLOWED}, {@link OrderErrorCode#ORDER_NOT_PAID}, {@link
   *     OrderErrorCode#ORDER_CANCEL_NEEDS_MANAGER} or a precondition code
   */
  @Transactional
  public Order changeByStaff(
      UUID orderId, OrderStatus to, IfMatch precondition, Why why, StaffMember staff) {
    Order order = find(orderId);
    if (!staff.worksAt(order.getLocationId())) {
      throw notFound();
    }
    precondition.check(order.getVersion());
    if (HANDED_OVER.contains(to)
        && order.isPayableAtTill()
        && (staff.till().isPresent() || order.getSource().device().isPresent())) {
      throw new DomainException(
          OrderErrorCode.ORDER_NOT_PAID, "Take the payment before you hand the order over");
    }
    if (HANDED_OVER.contains(to)) {
      requireSettledAtTill(order);
    }
    OrderStatus from = order.moveTo(to);
    // Checked after the move, so an order nobody can cancel says so instead of naming a manager.
    if (to == OrderStatus.CANCELLED && !staff.manager() && order.isCancelledByManagers()) {
      UUID approval =
          why.approvalId()
              .orElseThrow(() ->
                  new DomainException(
                      OrderErrorCode.ORDER_CANCEL_NEEDS_MANAGER,
                      "Ask a manager or an owner to cancel an order that is paid or that was"
                          + " taken at a till."));
      approvals.use(
          approval,
          ApprovedAction.CANCEL_ORDER,
          Optional.of(orderId),
          Optional.empty(),
          staff.userId(),
          order.getLocationId());
    }
    return record(
        order,
        staff.operator()
            ? OrderStatusChange.byOperator(
                orderId, from, to, staff.userId(), why.reason(), CLOCK.instant())
            : OrderStatusChange.byUser(
                orderId, from, to, staff.userId(), why.reason(), CLOCK.instant()));
  }

  /** What tills took for an order is its total, or nothing, before the guest leaves with it. */
  private static void requireSettledAtTill(Order order) {
    Money due = order.getDue();
    Money giveBack = order.getGiveBack();
    if (order.getHeldAtTill().amount().signum() > 0 && due.amount().signum() > 0) {
      throw new DomainException(
          OrderErrorCode.ORDER_NOT_PAID,
          "Take the other %s before you hand the order over"
              .formatted(due.amount().toPlainString()));
    }
    if (giveBack.amount().signum() > 0) {
      throw new DomainException(
          OrderErrorCode.ORDER_NOT_PAID,
          "Give %s back to the guest before you hand the order over"
              .formatted(giveBack.amount().toPlainString()));
    }
  }

  /**
   * Cancels an order for the signed-in customer who placed it, before the kitchen starts.
   *
   * @param orderId the order
   * @param customerId the signed-in customer
   * @param precondition the version the customer read
   * @param reason why; blank for none
   * @return the order after the change
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND} when the order is not
   *     theirs, {@link OrderErrorCode#ORDER_CANCEL_TOO_LATE} or a precondition code
   */
  @Transactional
  public Order cancelByCustomer(
      UUID orderId, UUID customerId, IfMatch precondition, String reason) {
    Order order = find(orderId);
    if (!(order.getCustomer() instanceof OrderCustomer.SignedIn signedIn)
        || !signedIn.userId().equals(customerId)) {
      throw notFound();
    }
    precondition.check(order.getVersion());
    OrderStatus from = order.cancelForCustomer();
    return record(
        order,
        OrderStatusChange.byUser(
            orderId, from, OrderStatus.CANCELLED, customerId, reason, CLOCK.instant()));
  }

  /**
   * Moves an order for the system, such as the job that cancels abandoned online orders. Runs in
   * the caller's transaction.
   *
   * @param orderId the order
   * @param to the status asked for
   * @param reason why, kept in the history
   * @return the order after the change
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     OrderErrorCode#ORDER_STATUS_NOT_ALLOWED} or {@link OrderErrorCode#ORDER_NOT_PAID}
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public Order changeBySystem(UUID orderId, OrderStatus to, String reason) {
    Order order = find(orderId);
    OrderStatus from = order.moveTo(to);
    return record(order, OrderStatusChange.bySystem(orderId, from, to, reason, CLOCK.instant()));
  }

  /**
   * Accepts an order without staff when it is due for it (KAN-306), as {@link #changeBySystem}
   * does, so its history, events, email and printing match an accept by staff. Any other order is
   * left alone: one that waits for its card payment, one a person or a job already moved, and one
   * whose location leaves orders to staff. Runs in the caller's transaction, so a change someone
   * else commits first fails the version check instead of being overwritten.
   *
   * @param orderId the order
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void acceptAutomatically(UUID orderId) {
    if (find(orderId).isDueForAutoAccept()) {
      changeBySystem(orderId, OrderStatus.CONFIRMED, ACCEPTED_AUTOMATICALLY);
    }
  }

  /**
   * Accepts an order in the name of the staff member who just took it (KAN-367). Runs in the
   * caller's transaction.
   *
   * @param staffId the staff member
   * @param orderId the order
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void acceptTakenBy(UUID staffId, UUID orderId) {
    Order order = find(orderId);
    OrderStatus from = order.moveTo(OrderStatus.CONFIRMED);
    record(
        order,
        OrderStatusChange.byUser(
            orderId, from, OrderStatus.CONFIRMED, staffId, "", CLOCK.instant()));
  }

  /**
   * Moves a confirmed order to preparing because the kitchen started it (KAN-383). Any other order
   * stays as it is. Runs in the caller's transaction.
   *
   * @param orderId the order
   * @param person who started it, or empty for a kitchen screen
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void startFromKitchen(UUID orderId, Optional<UUID> person) {
    Order order = find(orderId);
    if (order.getStatus() == OrderStatus.CONFIRMED) {
      moveFromKitchen(order, OrderStatus.PREPARING, person, STARTED_ON_SCREEN);
    }
  }

  /**
   * Makes an order ready because the kitchen finished it (KAN-370). An order that is no longer
   * being prepared stays as it is. Runs in the caller's transaction.
   *
   * @param orderId the order
   * @param person who finished it, or empty for a kitchen screen
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void readyFromKitchen(UUID orderId, Optional<UUID> person) {
    Order order = find(orderId);
    if (order.getStatus() != OrderStatus.CONFIRMED && order.getStatus() != OrderStatus.PREPARING) {
      return;
    }
    OrderStatus ready =
        order.getFulfillment() == Fulfillment.PICKUP
            ? OrderStatus.READY_FOR_PICKUP
            : OrderStatus.READY;
    moveFromKitchen(order, ready, person, READY_ON_SCREEN);
  }

  /** Records the change in the person's name, or with the screen's words when nobody is named. */
  private void moveFromKitchen(
      Order order, OrderStatus to, Optional<UUID> person, String onScreen) {
    UUID orderId = order.getId();
    if (person.isEmpty()) {
      changeBySystem(orderId, to, onScreen);
      return;
    }
    OrderStatus from = order.moveTo(to);
    record(order, OrderStatusChange.byUser(orderId, from, to, person.get(), "", CLOCK.instant()));
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void advance(UUID orderId, OrderStatus to, String reason) {
    Order order = find(orderId);
    if (OrderTransitions.allowed(order.getFulfillment(), order.getStatus(), to)) {
      changeBySystem(orderId, to, reason);
    }
  }

  /**
   * Records that an order's payment arrived, so staff can accept it (BR-023). Runs in the caller's
   * transaction, such as the one that handles the payment provider's webhook. A payment that
   * arrives after the order was cancelled is recorded, so the money can be paid back, but publishes
   * no {@link OrderPaid}, since no confirmation goes out for a cancelled order.
   *
   * @param orderId the order
   * @return the order after the change
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, or {@link
   *     OrderErrorCode#ORDER_ALREADY_REFUNDED} when the order's money was already paid back
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public Order recordPaymentReceived(UUID orderId) {
    Order order = find(orderId);
    boolean changed = order.recordPaymentReceived();
    Order saved = orders.saveAndFlush(order);
    if (changed && saved.getStatus() != OrderStatus.CANCELLED) {
      // An online order earns its loyalty points when it is paid (ADR 0018).
      coupons.markUsed(saved.getId());
      loyalty.earn(saved.getId());
      events.publishEvent(new OrderPaid(saved.getId(), saved.getLocationId()));
    }
    return saved;
  }

  /**
   * Records at a till that an order's whole total was paid (KAN-375). No email goes out, as for any
   * order paid at the restaurant. Runs in the caller's transaction.
   *
   * @param orderId the order
   * @param method how it was paid
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void recordPaidAtTill(UUID orderId, PaymentMethod method) {
    paidAtTill(orderId, order -> order.payAtTill(method));
  }

  /**
   * As {@link #recordPaidAtTill}, with one of the location's own ways to pay (KAN-461).
   *
   * @param orderId the order
   * @param tenderId which way to pay
   * @param name what it is called now
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void recordPaidWithCustomTender(UUID orderId, UUID tenderId, String name) {
    paidAtTill(orderId, order -> order.payWithCustomTender(tenderId, name));
  }

  private void paidAtTill(UUID orderId, Consumer<Order> payment) {
    recordAtTill(orderId, payment);
  }

  /**
   * Records what a till did with an order's payments, so that every screen shows it. Runs in the
   * caller's transaction.
   *
   * @param orderId the order
   * @param payment changes the order
   * @return the order after it
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public Order recordAtTill(UUID orderId, Consumer<Order> payment) {
    Order order = find(orderId);
    payment.accept(order);
    Order saved = orders.saveAndFlush(order);
    events.publishEvent(new OrderPaidAtTill(orderId, saved.getLocationId()));
    return saved;
  }

  /**
   * Saves a status change with its history row and publishes {@link OrderStatusChanged}, all in the
   * current transaction.
   *
   * @param order the order, already at its new status
   * @param change the history row for the change
   * @return the saved order, with its new version
   */
  private Order record(Order order, OrderStatusChange change) {
    if (change.getToStatus() == OrderStatus.PREPARING) {
      order.startInKitchen(change.getChangedAt());
    }
    Order saved = orders.saveAndFlush(order);
    history.save(change);
    updateRewards(saved, change.getToStatus());
    events.publishEvent(
        new OrderStatusChanged(
            saved.getId(),
            saved.getLocationId(),
            change.getFromStatus().orElseThrow(),
            change.getToStatus(),
            change.getChangedAt()));
    return saved;
  }

  /**
   * Keeps the order's loyalty points in step with its status, in the same transaction (ADR 0018). A
   * cancel, including an abandoned online order, gives back the points it spent and takes back what
   * it earned. A cash order earns when it is delivered or picked up; an online order earned when it
   * was paid. Each call is safe to repeat, so a status reached twice changes nothing more.
   *
   * <p>The order's coupon use follows the same steps (BR-014, KAN-333): it is kept for good when
   * the order earns, and given back when it is cancelled. While the restaurant still holds a card
   * payment the refund that follows gives the use back, once the customer has their money. The
   * coupon always comes before the points, as at checkout, so the two never wait for each other.
   */
  private void updateRewards(Order order, OrderStatus to) {
    if (to == OrderStatus.CANCELLED) {
      if (!order.holdsCardPayment()) {
        coupons.release(order.getId());
      }
      loyalty.cancel(order.getId());
    } else if (order.isPaidAtHandover() && order.getPaymentStatus() != PaymentStatus.REFUNDED) {
      coupons.markUsed(order.getId());
      // A guest who paid a delivery service is that service's customer (KAN-460).
      if (!order.getPaymentMethod().isDeliveryService()) {
        loyalty.earn(order.getId());
      }
    }
  }

  /**
   * Finds an order of the current tenant.
   *
   * @param orderId the order
   * @return the order
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND} when there is no such order
   */
  private Order find(UUID orderId) {
    return orders.findById(orderId).orElseThrow(OrderStatuses::notFound);
  }

  /**
   * The error for an order the caller can't see.
   *
   * @return the error
   */
  private static DomainException notFound() {
    return new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order");
  }

  /**
   * Why a worker moves an order, and what lets them.
   *
   * @param reason why, such as a cancellation reason; blank for none
   * @param approvalId a manager's approval, or empty
   */
  public record Why(String reason, Optional<UUID> approvalId) {}
}
