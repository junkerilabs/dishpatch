package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.OrderDiscounted;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.TaxExemption;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.pricing.OrderPricing;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.ApprovedAction;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffApprovals;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Takes the sales tax off an order that staff took, for a buyer who is exempt from it (KAN-491),
 * until the order is paid. Staff always need a manager for it, because the restaurant owes the tax
 * if the buyer isn't exempt. The order stays without tax when its dishes change.
 */
@Service
public class TaxExemptions {

  private final OrderRepository orders;
  private final OrderPricing pricing;
  private final StaffApprovals approvals;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param orders reads and saves orders
   * @param pricing prices the order again
   * @param approvals uses a manager's approval up
   * @param events publishes the change and its audit event
   */
  TaxExemptions(
      OrderRepository orders,
      OrderPricing pricing,
      StaffApprovals approvals,
      ApplicationEventPublisher events) {
    this.orders = orders;
    this.pricing = pricing;
    this.approvals = approvals;
    this.events = events;
  }

  /**
   * Takes the tax off, or puts another buyer in place of the one the order has.
   *
   * @param orderId the order
   * @param ask who the buyer is
   * @param precondition the version the staff member read
   * @param staff who does it
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     OrderErrorCode#TAX_EXEMPTION_NOT_ALLOWED}, {@link
   *     OrderErrorCode#TAX_EXEMPTION_NEEDS_MANAGER}, a precondition code or the approval's own
   */
  @Transactional
  public void give(UUID orderId, Ask ask, IfMatch precondition, StaffMember staff) {
    Order order = changeable(orderId, precondition, staff);
    TaxExemption exemption = new TaxExemption(ask.name(), ask.number(), staff.userId());
    String approved =
        approver(order, ask.approvalId(), staff)
            .map(manager -> ", approved by user " + manager)
            .orElse("");
    price(order, exemption);
    save(
        order,
        audit("TAX_EXEMPTION_GIVEN", order, staff).withDetail(exemption.number() + approved));
  }

  /**
   * Charges the tax again. An order that isn't exempt stays as it is.
   *
   * @param orderId the order
   * @param precondition the version the staff member read
   * @param staff who does it
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     OrderErrorCode#TAX_EXEMPTION_NOT_ALLOWED} or a precondition code
   */
  @Transactional
  public void remove(UUID orderId, IfMatch precondition, StaffMember staff) {
    Order order = changeable(orderId, precondition, staff);
    if (order.getTaxExemption().isEmpty()) {
      return;
    }
    price(order, null);
    save(order, audit("TAX_EXEMPTION_REMOVED", order, staff));
  }

  private Order changeable(UUID orderId, IfMatch precondition, StaffMember staff) {
    Order order =
        orders
            .findById(orderId)
            .filter(found -> staff.worksAt(found.getLocationId()))
            .orElseThrow(OrderQueries::notFound);
    precondition.check(order.getVersion());
    if (!order.takesStaffDiscount()) {
      throw new DomainException(
          OrderErrorCode.TAX_EXEMPTION_NOT_ALLOWED,
          "Only an order that staff took and nobody paid for yet can go without sales tax.");
    }
    return order;
  }

  private Optional<UUID> approver(Order order, Optional<UUID> approvalId, StaffMember staff) {
    if (staff.manager()) {
      return Optional.empty();
    }
    UUID approval =
        approvalId.orElseThrow(() ->
            new DomainException(
                OrderErrorCode.TAX_EXEMPTION_NEEDS_MANAGER,
                "A manager has to see the buyer's certificate before the tax comes off."));
    return Optional.of(
        approvals.use(
            approval,
            ApprovedAction.TAX_EXEMPT,
            Optional.of(order.getId()),
            Optional.empty(),
            staff.userId(),
            order.getLocationId()));
  }

  /** The dishes and what is off them stay, so only the tax and the total are others. */
  private void price(Order order, @Nullable TaxExemption exemption) {
    order.exemptFromTax(exemption);
    order.repriceChanged(
        order.getStaffDiscount().orElse(null),
        pricing.price(order.repricedWith(order.getStaffDiscountAmount())));
  }

  private void save(Order order, AuditEvent audit) {
    if (order.getGiveBack().amount().signum() > 0) {
      throw new DomainException(
          OrderErrorCode.TAX_EXEMPTION_NOT_ALLOWED,
          "The guest paid more than the order would come to. Give a part of it back first.");
    }
    orders.saveAndFlush(order);
    events.publishEvent(new OrderDiscounted(order.getId(), order.getLocationId()));
    events.publishEvent(audit);
  }

  private static AuditEvent audit(String action, Order order, StaffMember staff) {
    return new AuditEvent(
        action, AuditEvent.Outcome.SUCCESS, staff.userId(), "order", order.getId().toString());
  }

  /**
   * The buyer whom staff take the tax off for.
   *
   * @param name who buys
   * @param number the number of their exemption certificate
   * @param approvalId a manager's approval, or empty
   */
  public record Ask(String name, String number, Optional<UUID> approvalId) {}
}
