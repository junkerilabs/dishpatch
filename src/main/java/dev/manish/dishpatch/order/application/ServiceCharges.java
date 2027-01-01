package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.menu.DiningRooms;
import dev.manish.dishpatch.menu.DiningRooms.ServiceChargeRule;
import dev.manish.dishpatch.order.OrderChangedByStaff;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.domain.AddedServiceCharge;
import dev.manish.dishpatch.order.domain.AddedServiceCharge.Origin;
import dev.manish.dishpatch.order.domain.GivenDiscount;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.pricing.Fulfillment;
import dev.manish.dishpatch.pricing.OrderPricing;
import dev.manish.dishpatch.pricing.ServiceCharge;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.ApprovedAction;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffApprovals;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.util.Currency;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The service charge of orders at tables (KAN-492). A large group gets it by itself, and staff add
 * it to any other order. Taking off one that came by itself is a manager's decision, as a discount
 * above what staff may give is.
 */
@Service
public class ServiceCharges {

  private final OrderRepository orders;
  private final DiningRooms rooms;
  private final OrderPricing pricing;
  private final StaffApprovals approvals;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param orders reads and saves orders
   * @param rooms knows the owner's setting
   * @param pricing prices the order again
   * @param approvals uses a manager's approval
   * @param events publishes the change and its audit event
   */
  ServiceCharges(
      OrderRepository orders,
      DiningRooms rooms,
      OrderPricing pricing,
      StaffApprovals approvals,
      ApplicationEventPublisher events) {
    this.orders = orders;
    this.rooms = rooms;
    this.pricing = pricing;
    this.approvals = approvals;
    this.events = events;
  }

  /**
   * What a new order gets by itself.
   *
   * @param locationId the location
   * @param fulfillment how it is served; only guests who eat in are charged for service
   * @param guests how many they are, if staff said
   * @return the charge, or {@link AddedServiceCharge#NONE}
   */
  AddedServiceCharge ofNew(UUID locationId, Fulfillment fulfillment, Optional<Integer> guests) {
    if (fulfillment != Fulfillment.FOR_HERE || guests.isEmpty()) {
      return AddedServiceCharge.NONE;
    }
    return rooms
        .serviceCharge(locationId)
        .filter(rule -> isLarge(rule, guests))
        .map(rule -> AddedServiceCharge.of(charge(rule), Origin.GUESTS))
        .orElse(AddedServiceCharge.NONE);
  }

  /**
   * Puts the charge on an order whose group became large enough, and takes it off one that is so no
   * longer. What staff decided stays. The caller prices the order again.
   *
   * @param order the order, with its guests as they are now
   * @param before how many they were
   * @return whether the charge changed
   */
  boolean follow(Order order, Optional<Integer> before) {
    Optional<Integer> now = order.getSeating().guests();
    Origin origin = order.getServiceCharge().origin();
    if (!order.isChangeableByStaff(false)) {
      return false;
    }
    if (order.getFulfillment() != Fulfillment.FOR_HERE) {
      boolean charged = order.getServiceCharge().charge().isPresent();
      order.chargeForService(AddedServiceCharge.NONE);
      return charged;
    }
    if (now.equals(before) || origin == Origin.STAFF || origin == Origin.REMOVED) {
      return false;
    }
    Optional<ServiceChargeRule> rule = rooms.serviceCharge(order.getLocationId());
    boolean large = rule.filter(found -> isLarge(found, now)).isPresent();
    if (large && origin == null) {
      order.chargeForService(AddedServiceCharge.of(charge(rule.get()), Origin.GUESTS));
      return true;
    }
    // A check that was split off a large group has no guests of its own to count.
    if (!large && origin == Origin.GUESTS && before.isPresent()) {
      order.chargeForService(AddedServiceCharge.NONE);
      return true;
    }
    return false;
  }

  /**
   * Adds the owner's service charge to an order, or takes it off.
   *
   * @param orderId the order
   * @param charged whether it has the charge from now on
   * @param approvalId a manager's approval to take off one that came by itself, or empty
   * @param precondition the version the staff member read
   * @param staff who decides
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     OrderErrorCode#ORDER_NOT_CHANGEABLE}, {@link OrderErrorCode#SERVICE_CHARGE_NOT_SET}, {@link
   *     OrderErrorCode#SERVICE_CHARGE_NEEDS_MANAGER}, a precondition code or the approval's own
   */
  @Transactional
  public void set(
      UUID orderId,
      boolean charged,
      Optional<UUID> approvalId,
      IfMatch precondition,
      StaffMember staff) {
    Order order =
        orders
            .findLockedById(orderId)
            .filter(found -> staff.worksAt(found.getLocationId()))
            .orElseThrow(OrderQueries::notFound);
    precondition.check(order.getVersion());
    order.requireChangeableByStaff(false);
    AddedServiceCharge was = order.getServiceCharge();
    if (charged == was.charge().isPresent()) {
      return;
    }
    Optional<UUID> approvedBy = Optional.empty();
    if (charged) {
      ServiceChargeRule rule =
          rooms
              .serviceCharge(order.getLocationId())
              .orElseThrow(() ->
                  new DomainException(
                      OrderErrorCode.SERVICE_CHARGE_NOT_SET,
                      "The owner sets the service charge with the tables first."));
      order.chargeForService(
          AddedServiceCharge.of(
              charge(rule),
              isLarge(rule, order.getSeating().guests()) ? Origin.GUESTS : Origin.STAFF));
    } else {
      approvedBy = approver(order, approvalId, staff);
      order.chargeForService(AddedServiceCharge.REMOVED);
    }
    reprice(order);
    orders.saveAndFlush(order);
    events.publishEvent(
        new OrderChangedByStaff(orderId, order.getLocationId(), staff.userId(), false, false));
    String detail =
        "%s percent"
            .formatted(
                (charged ? order.getServiceCharge() : was)
                    .percent()
                    .stripTrailingZeros()
                    .toPlainString());
    events.publishEvent(
        new AuditEvent(
                charged ? "SERVICE_CHARGE_ADDED" : "SERVICE_CHARGE_REMOVED",
                AuditEvent.Outcome.SUCCESS,
                staff.userId(),
                "order",
                orderId.toString())
            .withDetail(
                approvedBy
                    .map(manager -> "%s, approved by user %s".formatted(detail, manager))
                    .orElse(detail)));
  }

  /**
   * Prices an order again whose dishes and discount stay.
   *
   * @param order the order
   */
  void reprice(Order order) {
    Optional<GivenDiscount> given = order.getStaffDiscount();
    Currency currency = order.getTotal().currency();
    Money off =
        given.map(discount -> new Money(discount.amount(), currency)).orElse(Money.zero(currency));
    order.repriceChanged(given.orElse(null), pricing.price(order.repricedWith(off)));
  }

  /** The manager who approved, or empty when the charge or the staff member needs none. */
  private Optional<UUID> approver(Order order, Optional<UUID> approvalId, StaffMember staff) {
    if (staff.manager() || order.getServiceCharge().origin() != Origin.GUESTS) {
      return Optional.empty();
    }
    UUID approval =
        approvalId.orElseThrow(() ->
            new DomainException(
                OrderErrorCode.SERVICE_CHARGE_NEEDS_MANAGER,
                "This group is charged for service by the owner's rule. Ask a manager to approve"
                    + " taking it off."));
    return Optional.of(
        approvals.use(
            approval,
            ApprovedAction.SERVICE_CHARGE,
            Optional.of(order.getId()),
            Optional.empty(),
            staff.userId(),
            order.getLocationId()));
  }

  private static boolean isLarge(ServiceChargeRule rule, Optional<Integer> guests) {
    return guests.isPresent() && rule.fromGuests().filter(from -> guests.get() >= from).isPresent();
  }

  private static ServiceCharge charge(ServiceChargeRule rule) {
    return new ServiceCharge(rule.percent(), rule.taxed());
  }
}
