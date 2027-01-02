package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.coupon.CouponCheck;
import dev.manish.dishpatch.coupon.CouponChecks;
import dev.manish.dishpatch.coupon.CouponQuote;
import dev.manish.dishpatch.coupon.CouponUsage;
import dev.manish.dishpatch.loyalty.LoyaltyOrders;
import dev.manish.dishpatch.loyalty.LoyaltyOrders.OrderLoyalty;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes;
import dev.manish.dishpatch.order.OrderDiscounted;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Uses a guest's points, a reward or a coupon on an order that staff took, until somebody pays
 * (KAN-499). The rules are the website's: the coupon and loyalty modules check them and hold the
 * use and the points under the same locks as at checkout, so nothing is used twice, also not at two
 * tills at once. Both go back when the order is cancelled, as for any order.
 */
@Service
public class OrderRewards {

  private final OrderRepository orders;
  private final CouponChecks couponChecks;
  private final CouponUsage couponUsage;
  private final LoyaltyOrders loyalty;
  private final LoyaltyQuotes loyaltyQuotes;
  private final RewardPricing rewards;
  private final AutomaticPricing automatic;
  private final StaffDiscounts discounts;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param orders reads and saves orders
   * @param couponChecks checks a code and works out its discount
   * @param couponUsage holds and gives back the coupon's use
   * @param loyalty spends and gives back points
   * @param loyaltyQuotes says what the guest may use
   * @param rewards reads the order as both modules do
   * @param automatic works out what comes off without a code
   * @param discounts prices the order again with everything that comes off it
   * @param events publishes the change and its audit event
   */
  @SuppressWarnings("java:S107") // Each collaborator is a separate concern.
  OrderRewards(
      OrderRepository orders,
      CouponChecks couponChecks,
      CouponUsage couponUsage,
      LoyaltyOrders loyalty,
      LoyaltyQuotes loyaltyQuotes,
      RewardPricing rewards,
      AutomaticPricing automatic,
      StaffDiscounts discounts,
      ApplicationEventPublisher events) {
    this.orders = orders;
    this.couponChecks = couponChecks;
    this.couponUsage = couponUsage;
    this.loyalty = loyalty;
    this.loyaltyQuotes = loyaltyQuotes;
    this.rewards = rewards;
    this.automatic = automatic;
    this.discounts = discounts;
    this.events = events;
  }

  /**
   * What the guest of an order may use on it. What it uses already is spent, so the points left are
   * without that.
   *
   * @param orderId the order
   * @param staff who asks
   * @return the guest's standing, how much they may pay with points and the rewards
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}
   */
  @Transactional(readOnly = true)
  public LoyaltyQuotes.Quote offer(UUID orderId, StaffMember staff) {
    OrderLoyalty order = rewards.loyaltyOf(find(orderId, staff), null, 0);
    return loyaltyQuotes.quote(
        new LoyaltyQuotes.QuoteRequest(
            order.customerId(),
            order.locationId(),
            order.zone(),
            order.lines(),
            order.subtotalAfterCoupon(),
            null,
            0));
  }

  /**
   * Uses a coupon, in place of the one the order may have.
   *
   * @param orderId the order
   * @param code the code as the guest says it
   * @param precondition the version the staff member read
   * @param staff who types it
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     OrderErrorCode#REWARDS_NOT_ALLOWED}, a precondition code or the coupon's own code for why
   *     it doesn't count
   */
  @Transactional
  public void useCoupon(UUID orderId, String code, IfMatch precondition, StaffMember staff) {
    Order order = changeable(orderId, precondition, staff);
    // First, so the order's own use doesn't stand in the way of the same coupon.
    couponUsage.release(orderId);
    Optional<UUID> account = rewards.accountOf(order);
    CouponQuote quote =
        couponChecks.check(
            new CouponCheck(
                code,
                order.getLocationId(),
                account,
                account.map(id -> !orders.existsByCustomerId(id)).orElse(false),
                rewards.couponLines(order),
                rewards.emailOf(order)));
    CheckoutPricing.requireMore(quote.discount(), automatic.on(order));
    // A code for one guest says who is at the counter, so the order counts as theirs (KAN-515).
    quote.guestEmail().ifPresent(order::isFor);
    couponUsage.reserve(quote, orderId, account);
    order.useRewards(
        new NewOrder.AppliedCoupon(quote.couponId(), quote.code()),
        order.getUsedRewards().withCoupon(quote.discount().amount()));
    save(order, "COUPON_USED_AT_TILL", quote.code() + whose(order), staff);
  }

  /**
   * Takes the coupon off and gives its use back. An order without one stays as it is.
   *
   * @param orderId the order
   * @param precondition the version the staff member read
   * @param staff who takes it off
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     OrderErrorCode#REWARDS_NOT_ALLOWED} or a precondition code
   */
  @Transactional
  public void removeCoupon(UUID orderId, IfMatch precondition, StaffMember staff) {
    Order order = changeable(orderId, precondition, staff);
    Optional<NewOrder.AppliedCoupon> coupon = order.getCoupon();
    if (coupon.isEmpty()) {
      return;
    }
    couponUsage.release(orderId);
    order.useRewards(null, order.getUsedRewards().withCoupon(null));
    save(order, "COUPON_REMOVED_AT_TILL", coupon.get().code(), staff);
  }

  /**
   * Pays a part with the guest's points, or uses a reward, in place of what the order used before.
   *
   * @param orderId the order
   * @param choice the reward or the points
   * @param precondition the version the staff member read
   * @param staff who does it
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     OrderErrorCode#REWARDS_NOT_ALLOWED}, a precondition code or the loyalty module's own code
   *     for why it can't be used
   */
  @Transactional
  public void usePoints(UUID orderId, Choice choice, IfMatch precondition, StaffMember staff) {
    Order order = changeable(orderId, precondition, staff);
    loyalty.withdraw(orderId);
    LoyaltyOrders.Placed spent =
        loyalty.place(
            rewards.loyaltyOf(
                order, choice.rewardId(), choice.points() == null ? 0 : choice.points()));
    order.useRewards(
        order.getCoupon().orElse(null),
        order
            .getUsedRewards()
            .withPoints(
                spent.discount().amount(),
                spent.pointsSpent(),
                choice.rewardId() == null ? null : nameOf(choice.rewardId(), orderId, staff)));
    save(
        order,
        "POINTS_USED_AT_TILL",
        "%d points%s".formatted(spent.pointsSpent(), whose(order)),
        staff);
  }

  /**
   * Gives the points back that an order uses. An order without any stays as it is.
   *
   * @param orderId the order
   * @param precondition the version the staff member read
   * @param staff who does it
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     OrderErrorCode#REWARDS_NOT_ALLOWED} or a precondition code
   */
  @Transactional
  public void removePoints(UUID orderId, IfMatch precondition, StaffMember staff) {
    Order order = changeable(orderId, precondition, staff);
    if (order.getUsedRewards().points() == null) {
      return;
    }
    int back = loyalty.withdraw(orderId);
    order.useRewards(order.getCoupon().orElse(null), order.getUsedRewards().withoutPoints());
    save(order, "POINTS_RETURNED_AT_TILL", "%d points".formatted(back), staff);
  }

  /** The account it is used for, for the audit log: the order may name somebody else later. */
  private String whose(Order order) {
    return rewards.accountOf(order).map(" of user %s"::formatted).orElse("");
  }

  private String nameOf(UUID rewardId, UUID orderId, StaffMember staff) {
    return offer(orderId, staff).rewards().stream()
        .filter(reward -> reward.id().equals(rewardId))
        .map(LoyaltyQuotes.RewardOption::name)
        .findFirst()
        .orElse("Reward");
  }

  private Order find(UUID orderId, StaffMember staff) {
    return orders
        .findById(orderId)
        .filter(found -> staff.worksAt(found.getLocationId()))
        .orElseThrow(OrderQueries::notFound);
  }

  private Order changeable(UUID orderId, IfMatch precondition, StaffMember staff) {
    Order order = find(orderId, staff);
    precondition.check(order.getVersion());
    if (!order.takesRewards()) {
      throw new DomainException(
          OrderErrorCode.REWARDS_NOT_ALLOWED,
          "Points and coupons come off an order that staff took, until somebody pays for it.");
    }
    return order;
  }

  private void save(Order order, String action, String detail, StaffMember staff) {
    discounts.repriceWhole(order);
    orders.saveAndFlush(order);
    events.publishEvent(new OrderDiscounted(order.getId(), order.getLocationId()));
    events.publishEvent(
        new AuditEvent(
                action,
                AuditEvent.Outcome.SUCCESS,
                staff.userId(),
                "order",
                order.getId().toString())
            .withDetail(detail));
  }

  /**
   * What a guest chose to use: a reward or points.
   *
   * @param rewardId the reward, or {@code null}
   * @param points the points, or {@code null}
   */
  public record Choice(@Nullable UUID rewardId, @Nullable Integer points) {}
}
