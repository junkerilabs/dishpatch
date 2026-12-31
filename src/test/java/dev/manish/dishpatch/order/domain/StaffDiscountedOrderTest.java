package dev.manish.dishpatch.order.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.pricing.OrderPricing;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/** What a staff discount does to the amounts an order keeps (KAN-376). */
class StaffDiscountedOrderTest {

  private static final Currency USD = Currency.getInstance("USD");

  private final OrderPricing pricing = new OrderPricing();

  @Test
  void staffDiscount_comesOnTopOfTheCoupon_andTheLinesStillAddUp() {
    Order order = tillOrder();
    final BigDecimal before = order.getBreakdown().total().amount();
    BigDecimal coupon = order.getBreakdown().discount().amount();

    discount(order, "3.00");

    assertThat(order.getBreakdown().discount().amount()).isEqualByComparingTo(coupon.add(usd("3")));
    assertThat(order.getDiscountable())
        .isEqualTo(order.getBreakdown().subtotal().minus(new Money(coupon.setScale(2), USD)));
    assertThat(order.getTotal()).isEqualTo(order.getBreakdown().total());
    assertThat(order.getTotal().amount()).isLessThan(before);
    assertThat(sum(order, OrderLine::getDiscountShare)).isEqualByComparingTo(coupon.add(usd("3")));
    assertThat(sum(order, OrderLine::getTaxShare))
        .isEqualByComparingTo(order.getBreakdown().tax().amount());
  }

  @Test
  void anotherDiscount_replacesTheFirst_andNoneBringsThePriceBack() {
    Order order = tillOrder();
    final Money before = order.getTotal();
    discount(order, "3.00");
    discount(order, "1.00");

    assertThat(order.getStaffDiscount().orElseThrow().amount()).isEqualByComparingTo("1.00");
    order.removeStaffDiscount(pricing.price(order.repricedWith(Money.zero(USD))));

    assertThat(order.getTotal()).isEqualTo(before);
    assertThat(order.getStaffDiscount()).isEmpty();
  }

  @Test
  void onlyUnpaidOrdersThatStaffTook_takeDiscounts() {
    Order cancelled = tillOrder();
    cancelled.moveTo(OrderStatus.CANCELLED);
    Order paid = tillOrder();
    paid.payAtTill(PaymentMethod.CASH_AT_TILL);

    assertThat(tillOrder().takesStaffDiscount()).isTrue();
    assertThat(cancelled.takesStaffDiscount()).isFalse();
    assertThat(paid.takesStaffDiscount()).isFalse();
    assertThat(OrderStatusPropertiesTest.cashPickup().takesStaffDiscount()).isFalse();
    assertThatIllegalStateException().isThrownBy(() -> discount(paid, "1.00"));
  }

  @Test
  void blankNote_isNone_andAnotherReasonNeedsOne() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new GivenDiscount(usd("1"), null, GivenDiscount.Reason.OTHER, " "));
    assertThat(new GivenDiscount(usd("1"), null, GivenDiscount.Reason.MISTAKE, " ").note())
        .isNull();
    assertThat(new GivenDiscount(usd("1"), null, GivenDiscount.Reason.OTHER, " Cold ").note())
        .isEqualTo("Cold");
  }

  private void discount(Order order, String amount) {
    order.discountByStaff(
        new GivenDiscount(usd(amount), null, GivenDiscount.Reason.COMPLAINT, null),
        pricing.price(order.repricedWith(new Money(usd(amount), USD))));
  }

  private static BigDecimal sum(Order order, Function<OrderLine, BigDecimal> share) {
    return order.getLines().stream().map(share).reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  private static BigDecimal usd(String amount) {
    return new BigDecimal(amount).setScale(2);
  }

  private static Order tillOrder() {
    return Order.place(
        OrderFixtures.forHere(
            OrderFixtures.guestPickup(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "MS-1"),
            "Table 12"));
  }
}
