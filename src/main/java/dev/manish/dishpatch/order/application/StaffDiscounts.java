package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.location.LocationOrdering;
import dev.manish.dishpatch.order.OrderDiscounted;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.domain.GivenDiscount;
import dev.manish.dishpatch.order.domain.GivenLineDiscount;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderLine;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.pricing.LineDiscount;
import dev.manish.dishpatch.pricing.OrderPricing;
import dev.manish.dishpatch.pricing.StaffDiscount;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.ApprovedAction;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffApprovals;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Takes something off an order that staff took, until it is paid: off all of it (KAN-376) or off
 * one dish (KAN-490). The order has one staff discount and so has each dish, a new one replaces it,
 * and the owner's limit is for all of them together, so nobody passes it in small steps.
 */
@Service
public class StaffDiscounts {

  private static final BigDecimal ALL = BigDecimal.valueOf(100);

  private final OrderRepository orders;
  private final OrderPricing pricing;
  private final LocationOrdering locations;
  private final StaffApprovals approvals;
  private final RewardPricing rewards;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param orders reads and saves orders
   * @param pricing prices the order again
   * @param locations reads what staff may give without a manager
   * @param approvals uses a manager's approval up
   * @param rewards keeps a coupon and points in step with the dishes
   * @param events publishes the change and its audit event
   */
  StaffDiscounts(
      OrderRepository orders,
      OrderPricing pricing,
      LocationOrdering locations,
      StaffApprovals approvals,
      RewardPricing rewards,
      ApplicationEventPublisher events) {
    this.orders = orders;
    this.pricing = pricing;
    this.locations = locations;
    this.approvals = approvals;
    this.rewards = rewards;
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
    Optional<UUID> approvedBy =
        approver(order, order.getLineDiscounts().plus(off), off, ask.approvalId(), staff);
    order.discountByStaff(
        new GivenDiscount(
            off.amount(),
            ask.discount().unit() == StaffDiscount.Unit.PERCENT ? ask.discount().value() : null,
            ask.reason(),
            ask.note(),
            staff.userId()),
        pricing.price(order.repricedWith(off)));
    rewards.earnOnWhatIsPaid(order);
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
    rewards.earnOnWhatIsPaid(order);
    save(
        order,
        new AuditEvent(
            "STAFF_DISCOUNT_REMOVED",
            AuditEvent.Outcome.SUCCESS,
            staff.userId(),
            "order",
            orderId.toString()));
  }

  /**
   * Gives a discount on one dish, in place of the one it may have. The order's own discount stays:
   * a percent is worked out again on what is left.
   *
   * @param orderId the order
   * @param lineId the dish's line on it
   * @param ask what to take off and why
   * @param precondition the version the staff member read
   * @param staff who gives it
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     OrderErrorCode#DISCOUNT_NOT_ALLOWED}, {@link OrderErrorCode#DISCOUNT_NEEDS_MANAGER}, {@code
   *     VALIDATION_FAILED} for a price that is not lower, a precondition code or the approval's own
   */
  @Transactional
  public void giveOnLine(
      UUID orderId, UUID lineId, LineAsk ask, IfMatch precondition, StaffMember staff) {
    Order order = discountable(orderId, precondition, staff);
    OrderLine line = lineOf(order, lineId);
    LineDiscount discount = new LineDiscount(ask.kind(), ask.value(), line.getQuantity());
    BigDecimal amount = discount.off(line.getUnitPrice(), line.getQuantity());
    if (amount.signum() <= 0) {
      throw new DomainException(
          PlatformErrorCode.VALIDATION_FAILED,
          "That takes nothing off. One %s costs %s."
              .formatted(line.getItemName(), line.getUnitPrice().toPlainString()));
    }
    final Money givenBefore = order.getGivenByStaff();
    order.discountLine(
        lineId,
        new GivenLineDiscount(
            amount,
            discount.kind(),
            discount.value(),
            discount.units(),
            ask.reason(),
            ask.note(),
            staff.userId()));
    repriceWhole(order);
    Money off = new Money(amount, order.getTotal().currency());
    // Less than before needs nobody, whoever agreed to that.
    Optional<UUID> approvedBy =
        order.getGivenByStaff().isGreaterThan(givenBefore)
            ? approver(order, order.getGivenByStaff(), off, ask.approvalId(), staff)
            : Optional.empty();
    String detail =
        "%s %s off %d x %s (%s), %s"
            .formatted(
                amount.toPlainString(),
                off.currency().getCurrencyCode(),
                line.getQuantity(),
                line.getItemName(),
                discount.kind(),
                ask.reason());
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
   * Takes the discount of one dish back. A dish without one stays as it is.
   *
   * @param orderId the order
   * @param lineId the dish's line on it
   * @param precondition the version the staff member read
   * @param staff who takes it back
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     OrderErrorCode#DISCOUNT_NOT_ALLOWED} or a precondition code
   */
  @Transactional
  public void removeFromLine(UUID orderId, UUID lineId, IfMatch precondition, StaffMember staff) {
    Order order = discountable(orderId, precondition, staff);
    OrderLine line = lineOf(order, lineId);
    if (line.getStaffDiscount().isEmpty()) {
      return;
    }
    order.discountLine(lineId, null);
    repriceWhole(order);
    save(
        order,
        new AuditEvent(
                "STAFF_DISCOUNT_REMOVED",
                AuditEvent.Outcome.SUCCESS,
                staff.userId(),
                "order",
                orderId.toString())
            .withDetail("%d x %s".formatted(line.getQuantity(), line.getItemName())));
  }

  private static OrderLine lineOf(Order order, UUID lineId) {
    return order.getLines().stream()
        .filter(line -> line.getId().equals(lineId))
        .findFirst()
        .orElseThrow(OrderQueries::notFound);
  }

  /**
   * Prices an order again after a line of it, its coupon or its points changed, with the discount
   * it has on all of it.
   *
   * @param order the order
   */
  void repriceWhole(Order order) {
    rewards.reprice(order);
    Optional<GivenDiscount> whole = order.getStaffDiscount();
    Money off = wanted(order, whole);
    order.repriceChanged(
        whole.map(given -> given.comingTo(off.amount())).orElse(null),
        pricing.price(order.repricedWith(off)));
    rewards.earnOnWhatIsPaid(order);
  }

  /** What the discount on all of an order comes to, for what is on it now. */
  private Money wanted(Order order, Optional<GivenDiscount> whole) {
    Money left = order.getDiscountable();
    return whole
        // An amount that came to nothing, on dishes that are free by now, stays nothing.
        .filter(given -> given.percent() != null || given.amount().signum() > 0)
        .map(given -> pricing.staffDiscount(given.asked(), left))
        .orElse(Money.zero(left.currency()));
  }

  private Order discountable(UUID orderId, IfMatch precondition, StaffMember staff) {
    Order order =
        orders
            .findLockedById(orderId)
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

  /**
   * The manager who approved, or empty when the discount or the staff member needs none.
   *
   * @param order the order
   * @param all all that staff take off it then, which the limit is for
   * @param off this discount, which a manager approves
   */
  private Optional<UUID> approver(
      Order order, Money all, Money off, Optional<UUID> approvalId, StaffMember staff) {
    BigDecimal limit = locations.staffDiscountLimit(order.getLocationId());
    if (staff.manager()
        || all.amount().compareTo(share(order.getBreakdown().subtotal(), limit)) <= 0) {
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

  /**
   * Prices an order again after staff changed its dishes. The change itself is never refused, and
   * the discounts stay: percents are worked out again, and amounts take no more than there is. All
   * of them together may come to what staff give here without a manager, or to what they were when
   * that needed one, because a manager agreed to that much. Anything more comes off the discount on
   * all of the order first, and then off the dishes'.
   *
   * @param order the order, changed and not priced yet
   * @param foodBefore the food and drink before the change
   * @param staff who changed it
   * @return what the discounts that were kept to less would have come to
   */
  Limited reprice(Order order, Money foodBefore, StaffMember staff) {
    return reprice(order, foodBefore, order.getGivenByStaff(), staff);
  }

  /**
   * As {@link #reprice(Order, Money, StaffMember)}, for a check whose dishes came from another one
   * or went there: what came off them goes along.
   *
   * @param order the order, changed and not priced yet
   * @param foodBefore the food and drink before the change
   * @param givenBefore what staff took off before, with what the moved dishes brought or took along
   * @param staff who changed it
   * @return what the discounts that were kept to less would have come to
   */
  Limited reprice(Order order, Money foodBefore, Money givenBefore, StaffMember staff) {
    Optional<GivenDiscount> whole = order.getStaffDiscount();
    Money onLines = order.getLineDiscounts();
    rewards.reprice(order);
    Money wanted = wanted(order, whole);
    Money off = wanted;
    Map<UUID, Money> lines = Map.of();
    if (!staff.manager()) {
      Money allowed = most(order.getLocationId(), givenBefore, foodBefore, order.getLinesTotal());
      if (onLines.plus(wanted).isGreaterThan(allowed)) {
        if (onLines.isGreaterThan(allowed)) {
          lines = order.keepLineDiscountsTo(allowed);
          rewards.reprice(order);
        }
        off = allowed.minus(order.getLineDiscounts());
        if (off.isGreaterThan(wanted)) {
          off = wanted;
        }
      }
    }
    BigDecimal amount = off.amount();
    order.repriceChanged(
        whole.map(given -> given.comingTo(amount)).orElse(null),
        pricing.price(order.repricedWith(off)));
    rewards.earnOnWhatIsPaid(order);
    return new Limited(off.equals(wanted) ? Optional.empty() : Optional.of(wanted), lines);
  }

  /**
   * How much may stay of what staff took off an order, when a staff member changes the dishes.
   *
   * @param locationId the order's location
   * @param was all that came off before the change
   * @param foodBefore the food and drink before it
   * @param food the food and drink now
   * @return what staff give here without a manager, or what came off when that needed one
   */
  Money most(UUID locationId, Money was, Money foodBefore, Money food) {
    BigDecimal limit = locations.staffDiscountLimit(locationId);
    BigDecimal most = share(food, limit);
    if (was.amount().compareTo(share(foodBefore, limit)) > 0) {
      most = most.max(was.amount());
    }
    return new Money(most, food.currency());
  }

  private static BigDecimal share(Money food, BigDecimal percent) {
    return food.amount()
        .multiply(percent)
        .divide(ALL, food.currency().getDefaultFractionDigits(), RoundingMode.DOWN);
  }

  private void save(Order order, AuditEvent audit) {
    if (order.getGiveBack().amount().signum() > 0) {
      throw new DomainException(
          OrderErrorCode.DISCOUNT_NOT_ALLOWED,
          "The guest paid more than the order would come to. Give a part of it back first.");
    }
    orders.saveAndFlush(order);
    events.publishEvent(new OrderDiscounted(order.getId(), order.getLocationId()));
    events.publishEvent(audit);
  }

  /**
   * What discounts would have come to that were kept to less.
   *
   * @param whole the one on all of the order, or empty when it was not kept to less
   * @param lines those on single lines, by the line's id
   */
  public record Limited(Optional<Money> whole, Map<UUID, Money> lines) {

    /** Copies the lines. */
    public Limited {
      lines = Map.copyOf(lines);
    }
  }

  /**
   * A discount staff ask for on one dish.
   *
   * @param kind a percent, an amount, another price or all of it
   * @param value the percent, the amount or the price of one; {@code null} for a free dish
   * @param reason why
   * @param note more about it, or {@code null}
   * @param approvalId a manager's approval, or empty
   */
  public record LineAsk(
      LineDiscount.Kind kind,
      @Nullable BigDecimal value,
      GivenDiscount.Reason reason,
      @Nullable String note,
      Optional<UUID> approvalId) {}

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
