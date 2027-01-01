package dev.manish.dishpatch.order.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.pricing.LineDiscount;
import dev.manish.dishpatch.pricing.OrderPricing;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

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
        .isThrownBy(() -> new GivenDiscount(usd("1"), null, GivenDiscount.Reason.OTHER, " ", null));
    assertThat(new GivenDiscount(usd("1"), null, GivenDiscount.Reason.MISTAKE, " ", null).note())
        .isNull();
    assertThat(new GivenDiscount(usd("1"), null, GivenDiscount.Reason.OTHER, " Cold ", null).note())
        .isEqualTo("Cold");
  }

  @Test
  void dishOfItsOwnPrice_keepsThePriceForTheRest_andTheSharesAddUp() {
    Order order = tillOrder();
    final Money before = order.getTotal();
    final Money food = order.getBreakdown().subtotal();
    OrderLine line = order.getLines().getFirst();

    onLine(order, line, LineDiscount.Kind.FREE, null);

    assertThat(order.getBreakdown().subtotal()).isEqualTo(food);
    assertThat(order.getLineDiscounts().amount()).isEqualByComparingTo(line.getLineTotal());
    assertThat(line.getDiscountShare()).isGreaterThanOrEqualTo(line.getLineTotal());
    assertThat(line.getTaxShare()).isEqualByComparingTo("0");
    assertThat(order.getTotal().amount()).isLessThan(before.amount());
    assertThat(sum(order, OrderLine::getDiscountShare))
        .isEqualByComparingTo(order.getBreakdown().discount().amount());
    assertThat(sum(order, OrderLine::getTaxShare))
        .isEqualByComparingTo(order.getBreakdown().tax().amount());

    // The discount of all of it comes off what is left, and stays when the dish costs again.
    assertThat(order.getDiscountable().isNegative()).isFalse();
    discount(order, order.getDiscountable().amount().toPlainString());
    final BigDecimal whole = order.getStaffDiscount().orElseThrow().amount();
    assertThat(order.getGivenByStaff().amount())
        .isEqualByComparingTo(line.getLineTotal().add(whole));
    order.discountLine(line.getId(), null);
    order.repriceChanged(
        order.getStaffDiscount().orElseThrow(),
        pricing.price(order.repricedWith(new Money(whole, USD))));
    assertThat(order.getGivenByStaff().amount()).isEqualByComparingTo(whole);
    order.removeStaffDiscount(pricing.price(order.repricedWith(Money.zero(USD))));
    assertThat(order.getTotal()).isEqualTo(before);
  }

  @Test
  void keepLineDiscounts_cutsTheLastLineFirst_andSaysWhatItWouldHaveBeen() {
    Order order = tillOrder();
    List<OrderLine> lines = order.getLines();
    lines.forEach(line -> onLine(order, line, LineDiscount.Kind.AMOUNT, usd("2")));

    Map<UUID, Money> limited = order.keepLineDiscountsTo(new Money(usd("2.50"), USD));

    assertThat(limited)
        .containsExactly(Map.entry(lines.getLast().getId(), new Money(usd("2"), USD)));
    assertThat(lines.getLast().getStaffDiscount().orElseThrow().amount())
        .isEqualByComparingTo("0.50");
    assertThat(order.getLineDiscounts().amount()).isEqualByComparingTo("2.50");
  }

  private void onLine(
      Order order, OrderLine line, LineDiscount.Kind kind, @Nullable BigDecimal value) {
    BigDecimal off =
        new LineDiscount(kind, value, line.getQuantity())
            .off(line.getUnitPrice(), line.getQuantity());
    order.discountLine(
        line.getId(),
        new GivenLineDiscount(
            off,
            kind,
            value,
            line.getQuantity(),
            GivenDiscount.Reason.MISTAKE,
            null,
            UUID.randomUUID()));
    order.repriceChanged(null, pricing.price(order.repricedWith(Money.zero(USD))));
  }

  private void discount(Order order, String amount) {
    order.discountByStaff(
        new GivenDiscount(usd(amount), null, GivenDiscount.Reason.COMPLAINT, null, null),
        pricing.price(order.repricedWith(new Money(usd(amount), USD))));
  }

  private static BigDecimal sum(Order order, Function<OrderLine, BigDecimal> share) {
    return order.getLines().stream().map(share).reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  private static BigDecimal usd(String amount) {
    return new BigDecimal(amount).setScale(2);
  }

  private static Order tillOrder() {
    Order order =
        Order.place(
            OrderFixtures.forHere(
                OrderFixtures.guestPickup(
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    "MS-1"),
                "Table 12"));
    // As the database would give them.
    order.getLines().forEach(line -> ReflectionTestUtils.setField(line, "id", UUID.randomUUID()));
    order.useRewards(
        new NewOrder.AppliedCoupon(UUID.randomUUID(), "SAVE2"),
        UsedRewards.NONE.withCoupon(order.getBreakdown().discount().amount()));
    return order;
  }
}
