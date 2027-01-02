package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.coupon.CouponLine;
import dev.manish.dishpatch.coupon.CouponUsage;
import dev.manish.dishpatch.identity.CustomerContacts;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.loyalty.LoyaltyOrders;
import dev.manish.dishpatch.loyalty.LoyaltyOrders.OrderLoyalty;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes.PricedLine;
import dev.manish.dishpatch.menu.OrderableMenu;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.OrderLine;
import dev.manish.dishpatch.order.domain.UsedRewards;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * Keeps what a coupon and points or a reward take off a till's order in step with what is on it
 * (KAN-499). They come off what the dishes cost after their own discounts, the coupon first, as at
 * the website's checkout; what staff take off the whole order comes after them. One that no longer
 * fits the dishes comes off the order, and its use or its points go back to the guest.
 */
@Component
class RewardPricing {

  /** Stands for what staff named and priced themselves, which no coupon or reward is for. */
  private static final UUID NOT_ON_THE_MENU = new UUID(0, 0);

  private final CouponUsage coupons;
  private final LoyaltyOrders loyalty;
  private final OrderableMenu menu;
  private final LocationProfiles profiles;
  private final CustomerContacts contacts;

  /**
   * Creates the component.
   *
   * @param coupons keeps the uses of coupons
   * @param loyalty keeps the points
   * @param menu says which category a dish is in, which coupons are for
   * @param profiles the location's time zone
   * @param contacts finds the guest's account
   */
  RewardPricing(
      CouponUsage coupons,
      LoyaltyOrders loyalty,
      OrderableMenu menu,
      LocationProfiles profiles,
      CustomerContacts contacts) {
    this.coupons = coupons;
    this.loyalty = loyalty;
    this.menu = menu;
    this.profiles = profiles;
    this.contacts = contacts;
  }

  /**
   * Works out again what an order's coupon and points take off. The caller prices the order right
   * after. An order that uses neither stays as it is.
   *
   * @param order the order, with its dishes and their discounts as they are now
   */
  void reprice(Order order) {
    UsedRewards used = order.getUsedRewards();
    if (!used.any()) {
      return;
    }
    UUID orderId = order.getId();
    if (used.couponDiscount() != null) {
      Optional<Money> off = coupons.reprice(orderId, couponLines(order));
      if (off.isEmpty()) {
        coupons.release(orderId);
      }
      used = used.withCoupon(off.map(Money::amount).orElse(null));
      order.useRewards(off.isEmpty() ? null : order.getCoupon().orElseThrow(), used);
    }
    if (used.points() != null) {
      Optional<Money> off = loyalty.reprice(loyaltyOf(order, null, 0));
      if (off.isEmpty()) {
        loyalty.withdraw(orderId);
      }
      used =
          off.isEmpty()
              ? used.withoutPoints()
              : used.withPoints(off.get().amount(), used.points(), used.reward());
      order.useRewards(order.getCoupon().orElse(null), used);
    }
  }

  /**
   * Keeps what an order will earn to what the guest pays for, once it is priced: nothing for a part
   * that staff took off.
   *
   * @param order the order, priced
   */
  void earnOnWhatIsPaid(Order order) {
    if (order.getUsedRewards().points() != null) {
      loyalty.repriceEarning(
          loyaltyOf(order, afterCoupon(order).minus(order.getStaffDiscountAmount()), null, 0));
    }
  }

  /**
   * An order as loyalty reads it.
   *
   * @param order the order
   * @param rewardId the reward the guest chose, or {@code null}
   * @param points the points they pay with; 0 for none
   * @return the order after its dishes' discounts and its coupon
   */
  OrderLoyalty loyaltyOf(Order order, @Nullable UUID rewardId, int points) {
    return loyaltyOf(order, afterCoupon(order), rewardId, points);
  }

  private OrderLoyalty loyaltyOf(Order order, Money subtotal, @Nullable UUID rewardId, int points) {
    return new OrderLoyalty(
        order.getId(),
        accountOf(order).orElse(null),
        order.getLocationId(),
        profiles
            .find(order.getLocationId())
            .map(LocationProfiles.LocationProfile::timeZone)
            .orElseThrow(),
        order.getLines().stream()
            .filter(line -> line.getMenuItemId().isPresent())
            .map(line ->
                new PricedLine(
                    line.getMenuItemId().orElseThrow(),
                    line.getQuantity(),
                    one(order, line),
                    net(order, line)))
            .toList(),
        subtotal,
        rewardId,
        points);
  }

  /**
   * An order's dishes as coupons read them.
   *
   * @param order the order
   * @return its lines after their own discounts
   */
  List<CouponLine> couponLines(Order order) {
    Map<UUID, OrderableMenu.Item> items = menu.staffItems(order.getLocationId());
    return order.getLines().stream()
        .map(line -> {
          UUID item = line.getMenuItemId().orElse(NOT_ON_THE_MENU);
          OrderableMenu.Item sold = items.get(item);
          return new CouponLine(
              item,
              sold == null ? NOT_ON_THE_MENU : sold.categoryId(),
              one(order, line),
              net(order, line));
        })
        .toList();
  }

  /**
   * The account of the guest whom an order is for, which has their points and limits.
   *
   * @param order the order
   * @return the account that signs in with the email on the order, or empty
   */
  Optional<UUID> accountOf(Order order) {
    return switch (order.getCustomer()) {
      case OrderCustomer.SignedIn signedIn -> Optional.of(signedIn.userId());
      case OrderCustomer.Guest guest -> contacts.accountOf(guest.email());
      case OrderCustomer.WalkIn walkIn -> walkIn.email().flatMap(contacts::accountOf);
    };
  }

  private static Money afterCoupon(Order order) {
    Money food = order.getLinesTotal().minus(order.getLineDiscounts());
    BigDecimal coupon = order.getUsedRewards().couponDiscount();
    return coupon == null ? food : food.minus(new Money(coupon, food.currency()));
  }

  private static Money net(Order order, OrderLine line) {
    return new Money(
        line.getLineTotal().subtract(line.staffDiscountAmount()), order.getTotal().currency());
  }

  /** One of a dish without its choices, which is never more than one costs after its discount. */
  private static Money one(Order order, OrderLine line) {
    Money net = net(order, line);
    BigDecimal each =
        net.amount()
            .divide(
                BigDecimal.valueOf(line.getQuantity()),
                net.currency().getDefaultFractionDigits(),
                RoundingMode.DOWN);
    return new Money(each.min(line.getItemPrice()), net.currency());
  }
}
