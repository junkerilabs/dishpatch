package dev.manish.dishpatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Random;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Properties that hold for every order, checked on generated orders.
 *
 * <p>The orders come from a fixed seed, so a failure always repeats. jqwik was considered and left
 * out: its latest release (1.10.2 on Maven Central) is built on JUnit Platform 1.14, while this
 * project runs JUnit 6.
 */
class OrderPricingPropertiesTest {

  private static final Currency USD = Currency.getInstance("USD");
  private static final int CASES = 500;
  private static final BigDecimal HALF_CENT = new BigDecimal("0.005");

  private final OrderPricing pricing = new OrderPricing();

  static Stream<PricingRequest> orders() {
    Random random = new Random(20261219L);
    return Stream.generate(() -> order(random)).limit(CASES);
  }

  @ParameterizedTest
  @MethodSource("orders")
  void totalIsNeverNegativeAndIsTheSumOfItsParts(PricingRequest request) {
    PriceBreakdown breakdown = pricing.price(request).breakdown();

    assertThat(breakdown.total().isNegative()).isFalse();
    assertThat(breakdown.total().amount())
        .isEqualByComparingTo(
            breakdown
                .subtotal()
                .amount()
                .subtract(breakdown.discount().amount())
                .add(breakdown.tax().amount())
                .add(breakdown.restaurantFee().amount())
                .add(breakdown.deliveryFee().amount())
                .add(breakdown.tip().amount()));
  }

  @ParameterizedTest
  @MethodSource("orders")
  void taxIsWithinHalfCentOfExactTaxAfterDiscount(PricingRequest request) {
    PriceBreakdown breakdown = pricing.price(request).breakdown();

    BigDecimal exact =
        breakdown
            .subtotal()
            .amount()
            .subtract(breakdown.discount().amount())
            .multiply(request.charges().taxRate());
    assertThat(breakdown.tax().amount().subtract(exact).abs()).isLessThanOrEqualTo(HALF_CENT);
  }

  @ParameterizedTest
  @MethodSource("orders")
  void lineSharesAddUpToTheOrderAndNoLineIsRefundedMoreThanItPaid(PricingRequest request) {
    PricedOrder order = pricing.price(request);

    Money discounts = Money.zero(USD);
    Money taxes = Money.zero(USD);
    Money lines = Money.zero(USD);
    for (PricedLine line : order.lines()) {
      discounts = discounts.plus(line.discountShare());
      taxes = taxes.plus(line.taxShare());
      lines = lines.plus(line.lineTotal());
      Money paidForLine = line.lineTotal().minus(line.discountShare()).plus(line.taxShare());
      assertThat(paidForLine.isNegative()).isFalse();
      assertThat(line.discountShare().isNegative()).isFalse();
      assertThat(line.taxShare().isNegative()).isFalse();
    }
    assertThat(discounts).isEqualTo(order.breakdown().discount());
    assertThat(taxes).isEqualTo(order.breakdown().tax());
    assertThat(lines).isEqualTo(order.breakdown().subtotal());
  }

  private static PricingRequest order(Random random) {
    int lineCount = 1 + random.nextInt(6);
    List<PriceLine> lines = new ArrayList<>(lineCount);
    Money subtotal = Money.zero(USD);
    for (int i = 0; i < lineCount; i++) {
      List<Money> modifiers = new ArrayList<>();
      for (int m = random.nextInt(3); m > 0; m--) {
        modifiers.add(cents(random, 500));
      }
      PriceLine line = new PriceLine(cents(random, 5000), modifiers, 1 + random.nextInt(50));
      lines.add(line);
      subtotal = subtotal.plus(line.lineTotal());
    }
    BigDecimal discountFraction = BigDecimal.valueOf(random.nextInt(101), 2);
    Money discount =
        new Money(subtotal.amount().multiply(discountFraction).setScale(2, RoundingMode.DOWN), USD);
    LocationCharges charges =
        new LocationCharges(
            BigDecimal.valueOf(random.nextInt(15_001), 5),
            cents(random, 500),
            true,
            cents(random, 1000));
    Fulfillment fulfillment = random.nextBoolean() ? Fulfillment.PICKUP : Fulfillment.DELIVERY;
    return new PricingRequest(lines, fulfillment, charges, discount, cents(random, 5000));
  }

  private static Money cents(Random random, int maxCents) {
    return new Money(BigDecimal.valueOf(random.nextInt(maxCents + 1), 2), USD);
  }
}
