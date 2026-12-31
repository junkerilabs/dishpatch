package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.location.LocationOrdering;
import dev.manish.dishpatch.order.OrderDiscounted;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.domain.GivenDiscount;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.pricing.OrderPricing;
import dev.manish.dishpatch.pricing.StaffDiscount;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.ApprovedAction;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffApprovals;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Takes something off an order that staff took, until it is paid (KAN-376). An order has one staff
 * discount, and a new one replaces it, so nobody passes the owner's limit in small steps.
 */
@Service
public class StaffDiscounts {

  private static final BigDecimal ALL = BigDecimal.valueOf(100);

  private final OrderRepository orders;
  private final OrderPricing pricing;
  private final LocationOrdering locations;
  private final StaffApprovals approvals;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param orders reads and saves orders
   * @param pricing prices the order again
   * @param locations reads what staff may give without a manager
   * @param approvals uses a manager's approval up
   * @param events publishes the change and its audit event
   */
  StaffDiscounts(
      OrderRepository orders,
      OrderPricing pricing,
      LocationOrdering locations,
      StaffApprovals approvals,
      ApplicationEventPublisher events) {
    this.orders = orders;
    this.pricing = pricing;
    this.locations = locations;
    this.approvals = approvals;
    this.events = events;
  }

  /**
   * Gives a discount, in place of the one the order may have.
   *
   * @param orderId the order
   * @param ask what to take off and why
   * @param precondition the version the staff member read
   * @param staff who gives it
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     OrderErrorCode#DISCOUNT_NOT_ALLOWED}, {@link OrderErrorCode#DISCOUNT_NEEDS_MANAGER}, a
   *     precondition code or the approval's own
   */
  @Transactional
  public void give(UUID orderId, Ask ask, IfMatch precondition, StaffMember staff) {
    Order order = discountable(orderId, precondition, staff);
    Money off = pricing.staffDiscount(ask.discount(), order.getDiscountable());
    Optional<UUID> approvedBy = approver(order, off, ask.approvalId(), staff);
    order.discountByStaff(
        new GivenDiscount(
            off.amount(),
            ask.discount().unit() == StaffDiscount.Unit.PERCENT ? ask.discount().value() : null,
            ask.reason(),
            ask.note()),
        pricing.price(order.repricedWith(off)));
    String detail =
        "%s %s, %s"
            .formatted(
                off.amount().toPlainString(), off.currency().getCurrencyCode(), ask.reason());
    save(
        order,
        new AuditEvent(
                "STAFF_DISCOUNT_GIVEN",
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
   * Takes the order's staff discount back. An order without one stays as it is.
   *
   * @param orderId the order
   * @param precondition the version the staff member read
   * @param staff who takes it back
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     OrderErrorCode#DISCOUNT_NOT_ALLOWED} or a precondition code
   */
  @Transactional
  public void remove(UUID orderId, IfMatch precondition, StaffMember staff) {
    Order order = discountable(orderId, precondition, staff);
    if (order.getStaffDiscount().isEmpty()) {
      return;
    }
    Money none = Money.zero(order.getDiscountable().currency());
    order.removeStaffDiscount(pricing.price(order.repricedWith(none)));
    save(
        order,
        new AuditEvent(
            "STAFF_DISCOUNT_REMOVED",
            AuditEvent.Outcome.SUCCESS,
            staff.userId(),
            "order",
            orderId.toString()));
  }

  private Order discountable(UUID orderId, IfMatch precondition, StaffMember staff) {
    Order order =
        orders
            .findById(orderId)
            .filter(found -> staff.worksAt(found.getLocationId()))
            .orElseThrow(OrderQueries::notFound);
    precondition.check(order.getVersion());
    if (!order.takesStaffDiscount()) {
      throw new DomainException(
          OrderErrorCode.DISCOUNT_NOT_ALLOWED,
          "Only an order that staff took and nobody paid for yet can be discounted.");
    }
    return order;
  }

  /** The manager who approved, or empty when the discount or the staff member needs none. */
  private Optional<UUID> approver(
      Order order, Money off, Optional<UUID> approvalId, StaffMember staff) {
    BigDecimal limit = locations.staffDiscountLimit(order.getLocationId());
    BigDecimal allowed = order.getBreakdown().subtotal().amount().multiply(limit);
    if (staff.manager() || off.amount().multiply(ALL).compareTo(allowed) <= 0) {
      return Optional.empty();
    }
    UUID approval =
        approvalId.orElseThrow(() ->
            new DomainException(
                OrderErrorCode.DISCOUNT_NEEDS_MANAGER,
                "Staff take off at most %s percent here. Ask a manager to approve %s %s."
                    .formatted(
                        limit.stripTrailingZeros().toPlainString(),
                        off.amount().toPlainString(),
                        off.currency().getCurrencyCode())));
    return Optional.of(
        approvals.use(
            approval,
            ApprovedAction.DISCOUNT,
            Optional.of(order.getId()),
            Optional.of(off.amount()),
            staff.userId(),
            order.getLocationId()));
  }

  private void save(Order order, AuditEvent audit) {
    orders.saveAndFlush(order);
    events.publishEvent(new OrderDiscounted(order.getId(), order.getLocationId()));
    events.publishEvent(audit);
  }

  /**
   * A discount staff ask for.
   *
   * @param discount the share or amount
   * @param reason why
   * @param note more about it, or null
   * @param approvalId a manager's approval, or empty
   */
  public record Ask(
      StaffDiscount discount,
      GivenDiscount.Reason reason,
      String note,
      Optional<UUID> approvalId) {}
}
