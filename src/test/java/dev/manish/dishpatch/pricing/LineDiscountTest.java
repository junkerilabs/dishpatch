package dev.manish.dishpatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.manish.dishpatch.pricing.LineDiscount.Kind;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What comes off one dish, and how it goes back and is split with it (KAN-490). */
class LineDiscountTest {

  private final OrderPricing pricing = new OrderPricing();

  @ParameterizedTest
  @CsvSource(
      nullValues = "-",
      value = {
        // kind, value, units given for, unit price, quantity now, off
        "FREE, -, 2, 4.35, 2, 8.70",
        "FREE, -, 1, 4.35, 3, 4.35", // two more were added later, at the full price
        "FREE, -, 3, 4.35, 1, 4.35", // and two taken off
        "PERCENT, 10, 1, 4.35, 1, 0.43", // rounded down to the cent
        "PERCENT, 10, 2, 4.35, 2, 0.87",
        "PERCENT, 100, 1, 4.35, 1, 4.35",
        "AMOUNT, 2, 2, 4.35, 2, 2",
        "AMOUNT, 2, 1, 4.35, 5, 2",
        "AMOUNT, 20, 2, 4.35, 2, 8.70", // never more than the dishes cost
        "PRICE, 3, 2, 4.35, 2, 2.70",
        "PRICE, 3, 1, 4.35, 2, 1.35",
        "PRICE, 5, 1, 4.35, 1, 0", // a higher price takes nothing off
      })
  void off_isForTheDishesItWasGivenFor(
      Kind kind, BigDecimal value, int units, BigDecimal price, int quantity, BigDecimal off) {
    assertThat(new LineDiscount(kind, value, units).off(price, quantity)).isEqualByComparingTo(off);
  }

  @Test
  void valuesThatMeanNothing_areRefused() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new LineDiscount(Kind.FREE, BigDecimal.ONE, 1));
    assertThatIllegalArgumentException().isThrownBy(() -> new LineDiscount(Kind.PERCENT, null, 1));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new LineDiscount(Kind.PERCENT, new BigDecimal("100.01"), 1));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new LineDiscount(Kind.PRICE, BigDecimal.ZERO, 1));
    assertThatIllegalArgumentException().isThrownBy(() -> new LineDiscount(Kind.FREE, null, 0));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new PriceLine(usd("2.00"), List.of(), 1, usd("2.01")));
  }

  /** $30.00 of food: a $10.00 dish free, and 10% off the other $20.00, at 8% tax. */
  @Test
  void orderDiscountAndTax_areSharedByWhatIsLeftOfEachDish() {
    PricedOrder priced = priced();

    assertThat(priced.breakdown().subtotal()).isEqualTo(usd("30.00"));
    assertThat(priced.breakdown().discount()).isEqualTo(usd("12.00"));
    assertThat(priced.breakdown().tax()).isEqualTo(usd("1.44"));
    assertThat(priced.breakdown().total()).isEqualTo(usd("19.44"));
    assertThat(priced.lines())
        .extracting(PricedLine::discountShare)
        .containsExactly(usd("10.00"), usd("2.00"));
    assertThat(priced.lines())
        .extracting(PricedLine::taxShare)
        .containsExactly(usd("0.00"), usd("1.44"));
  }

  @Test
  void refundAndSplit_followWhatEachDishReallyCost() {
    UUID free = UUID.randomUUID();
    UUID paid = UUID.randomUUID();
    RefundableOrder order = refundable(free, paid);

    RefundQuote half =
        new RefundPricing().items(order, List.of(new RefundPricing.Selection(paid, 1)));

    assertThat(half.amount()).isEqualTo(usd("9.72"));
    assertThat(half.discountShare()).isEqualTo(usd("1.00"));
    assertThat(
            new RefundPricing()
                .items(
                    order,
                    List.of(
                        new RefundPricing.Selection(free, 1), new RefundPricing.Selection(paid, 2)))
                .amount())
        .isEqualTo(order.total());
    SplitPricing split = new SplitPricing();
    assertThat(split.share(order, order.total(), Map.of(), Map.of(free, 1))).isEqualTo(usd("0.00"));
    assertThat(split.share(order, order.total(), Map.of(free, 1), Map.of(paid, 1)))
        .isEqualTo(usd("9.72"));
  }

  private RefundableOrder refundable(UUID free, UUID paid) {
    PriceBreakdown parts = priced().breakdown();
    return new RefundableOrder(
        parts.subtotal(),
        parts.tax(),
        parts.discount(),
        parts.total(),
        usd("0.00"),
        List.of(
            new RefundableOrder.Line(free, usd("10.00"), 1, 0, usd("10.00")),
            new RefundableOrder.Line(paid, usd("10.00"), 2, 0)));
  }

  private PricedOrder priced() {
    return pricing.price(
        new PricingRequest(
            List.of(
                new PriceLine(usd("10.00"), List.of(), 1, usd("10.00")),
                new PriceLine(usd("8.00"), List.of(usd("2.00")), 2)),
            Fulfillment.PICKUP,
            new LocationCharges(new BigDecimal("0.08"), usd("0.00"), false, usd("0.00")),
            usd("2.00"),
            usd("0.00")));
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }
}
