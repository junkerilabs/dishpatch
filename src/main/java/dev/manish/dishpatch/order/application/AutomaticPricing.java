package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.cart.CheckedCart;
import dev.manish.dishpatch.coupon.AppliedDiscounts;
import dev.manish.dishpatch.coupon.AutomaticDiscounts;
import dev.manish.dishpatch.coupon.AutomaticDiscounts.DiscountedOrder;
import dev.manish.dishpatch.coupon.AutomaticDiscounts.Line;
import dev.manish.dishpatch.coupon.AutomaticDiscounts.Ordered;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.menu.OrderableMenu;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderLine;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.pricing.PriceLine;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Reads a cart or an order as the discounts without a code do (KAN-519). */
@Component
class AutomaticPricing {

  private final AutomaticDiscounts discounts;
  private final OrderableMenu menu;
  private final LocationProfiles profiles;
  private final Clock clock;

  /**
   * Creates the component.
   *
   * @param discounts works out what comes off
   * @param menu says which category a dish is in
   * @param profiles the location's time zone
   * @param clock when a cart is ordered
   */
  AutomaticPricing(
      AutomaticDiscounts discounts, OrderableMenu menu, LocationProfiles profiles, Clock clock) {
    this.discounts = discounts;
    this.menu = menu;
    this.profiles = profiles;
    this.clock = clock;
  }

  /**
   * What comes off a cart that is ordered now.
   *
   * @param cart the checked cart
   * @param zone the location's time zone
   * @param channel where it is ordered
   * @return the discounts and what each of its lines gets
   */
  AppliedDiscounts on(CheckedCart cart, ZoneId zone, OrderChannel channel) {
    Instant now = clock.instant();
    return discounts.on(
        new DiscountedOrder(
            cart.locationId(),
            zone,
            channel == OrderChannel.TILL,
            cart.lines().stream()
                .map(line -> {
                  PriceLine priced = line.priceLine();
                  return new Line(
                      line.itemId(),
                      line.categoryId(),
                      line.itemPrice(),
                      priced.unitPrice(),
                      Money.zero(line.itemPrice().currency()),
                      List.of(new Ordered(now, line.quantity())));
                })
                .toList(),
            List.of()));
  }

  /**
   * What comes off an order that staff took, for what is on it now. One that a till sold without a
   * connection gets nothing: its guest paid what the till asked for.
   *
   * @param order the order
   * @return the discounts and what each of its lines gets
   */
  AppliedDiscounts on(Order order) {
    UUID locationId = order.getLocationId();
    if (order.getSource().channel() != OrderChannel.TILL
        || order.getTakenOffline().isPresent()
        || (order.getAutomaticDiscounts().isEmpty() && !discounts.anyAt(locationId, true))) {
      return AppliedDiscounts.NONE;
    }
    Map<UUID, OrderableMenu.Item> items = menu.staffItems(locationId);
    Currency currency = order.getTotal().currency();
    return discounts.on(
        new DiscountedOrder(
            locationId,
            profiles
                .find(locationId)
                .map(LocationProfiles.LocationProfile::timeZone)
                .orElseThrow(OrderQueries::notFound),
            true,
            order.getLines().stream().map(line -> line(line, items, currency)).toList(),
            order.getAutomaticDiscounts()));
  }

  private static Line line(OrderLine line, Map<UUID, OrderableMenu.Item> items, Currency currency) {
    UUID item = line.getMenuItemId().orElse(null);
    OrderableMenu.Item sold = item == null ? null : items.get(item);
    return new Line(
        item,
        sold == null ? null : sold.categoryId(),
        new Money(line.getItemPrice(), currency),
        new Money(line.getUnitPrice(), currency),
        new Money(line.staffDiscountAmount(), currency),
        line.getOrdered().entrySet().stream()
            .map(some -> new Ordered(some.getKey(), some.getValue()))
            .toList());
  }

  /**
   * One of a dish as loyalty reads it: a dish that has no discount costs its own price, and the
   * others what is left of it.
   *
   * @param itemPrice the dish's own price
   * @param net what the line costs after its discounts
   * @param quantity how many the line has
   * @param discounted how many of them have a discount
   * @return the price of one without its choices
   */
  static Money one(Money itemPrice, Money net, int quantity, int discounted) {
    BigDecimal left =
        discounted > 0 && discounted < quantity
            ? net.amount()
            : net.amount()
                .divide(
                    BigDecimal.valueOf(quantity),
                    net.currency().getDefaultFractionDigits(),
                    RoundingMode.DOWN);
    return new Money(left.min(itemPrice.amount()), net.currency());
  }
}
