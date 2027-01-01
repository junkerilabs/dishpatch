package dev.manish.dishpatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class OrderPricingTest {

  private static final Currency USD = Currency.getInstance("USD");
  private static final LocationCharges EIGHT_PERCENT =
      new LocationCharges(new BigDecimal("0.08"), usd("2.50"), true, usd("5.00"));

  private final OrderPricing pricing = new OrderPricing();

  @Test
  void price_twoLinesWithCoupon_taxesWhatIsLeftAndSplitsSharesByLine() {
    PricingRequest request =
        new PricingRequest(
            List.of(
                new PriceLine(usd("10.00"), List.of(), 3),
                new PriceLine(usd("4.00"), List.of(usd("1.00")), 1)),
            Fulfillment.DELIVERY,
            EIGHT_PERCENT,
            usd("3.50"),
            usd("2.00"));

    PricedOrder order = pricing.price(request);

    PriceBreakdown breakdown = order.breakdown();
    assertThat(breakdown.subtotal()).isEqualTo(usd("35.00"));
    assertThat(breakdown.tax()).isEqualTo(usd("2.52"));
    assertThat(breakdown.deliveryFee()).isEqualTo(usd("5.00"));
    assertThat(breakdown.total()).isEqualTo(usd("43.52"));
    assertThat(order.lines())
        .extracting(PricedLine::lineTotal, PricedLine::discountShare, PricedLine::taxShare)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(usd("30.00"), usd("3.00"), usd("2.16")),
            org.assertj.core.groups.Tuple.tuple(usd("5.00"), usd("0.50"), usd("0.36")));
    assertThat(order.lines().get(1).unitPrice()).isEqualTo(usd("5.00"));
    assertThat(order.lines().get(1).quantity()).isEqualTo(1);
  }

  @Test
  void price_withServiceCharge_isPartOfWhatTheDiscountLeaves() {
    PriceLine line = new PriceLine(usd("20.05"), List.of(), 2);
    PricingRequest untaxed = served(line, new ServiceCharge(new BigDecimal("18"), false));
    PriceBreakdown breakdown = pricing.price(untaxed).breakdown();
    // 18 percent of 36.10 is 6.498.
    assertThat(breakdown.serviceCharge()).isEqualTo(usd("6.50"));
    assertThat(breakdown.tax()).isEqualTo(usd("2.89"));
    assertThat(breakdown.total()).isEqualTo(usd("46.49"));
  }

  @Test
  void price_withTaxedServiceCharge_taxesItWithTheFood_butNotTheDishes() {
    PriceLine line = new PriceLine(usd("20.05"), List.of(), 2);
    PricedOrder taxed = pricing.price(served(line, new ServiceCharge(new BigDecimal("18"), true)));
    assertThat(taxed.breakdown().tax()).isEqualTo(usd("3.41"));
    assertThat(taxed.lines().getFirst().taxShare()).isEqualTo(usd("2.89"));
  }

  @Test
  void serviceCharge_isAboveNothingAndAtMostAll() {
    for (String percent : List.of("0", "-1", "100.01")) {
      BigDecimal share = new BigDecimal(percent);
      assertThatIllegalArgumentException().isThrownBy(() -> new ServiceCharge(share, false));
    }
  }

  private static PricingRequest served(PriceLine line, ServiceCharge charge) {
    return new PricingRequest(
        List.of(line),
        Fulfillment.FOR_HERE,
        new LocationCharges(new BigDecimal("0.08"), usd("1.00"), false, usd("0.00")),
        usd("4.00"),
        usd("0.00"),
        Optional.of(charge));
  }

  @Test
  void price_forHere_costsWhatPickupDoes() {
    PriceLine line = new PriceLine(usd("10.00"), List.of(), 1);
    LocationCharges charges =
        new LocationCharges(new BigDecimal("0.08"), usd("1.00"), true, usd("4.00"));

    PricedOrder forHere =
        pricing.price(
            new PricingRequest(
                List.of(line), Fulfillment.FOR_HERE, charges, usd("0"), usd("2.00")));

    assertThat(forHere)
        .isEqualTo(
            pricing.price(
                new PricingRequest(
                    List.of(line), Fulfillment.PICKUP, charges, usd("0"), usd("2.00"))));
    assertThat(forHere.breakdown().deliveryFee()).isEqualTo(usd("0.00"));
  }

  @Test
  void tip_refusals_carryTheirCodes() {
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> pricing.tip(new BigDecimal("5.555"), USD))
        .satisfies(e -> assertThat(e.code()).isEqualTo(PricingErrorCode.TIP_SCALE));
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(() -> pricing.tip(new BigDecimal("-0.01"), USD))
        .satisfies(e -> assertThat(e.code()).isEqualTo(PricingErrorCode.NEGATIVE_TIP));
    assertThat(pricing.tip(new BigDecimal("5.500"), USD)).isEqualTo(usd("5.50"));
  }

  @Test
  void price_discountAboveSubtotal_isRefused() {
    PricingRequest request = request(usd("10.01"), usd("0.00"));

    assertThatIllegalArgumentException()
        .isThrownBy(() -> pricing.price(request))
        .withMessageContaining("discount");
  }

  @Test
  void price_discountOrTipInAnotherCurrency_isRefused() {
    Money euro = Money.of("1.00", "EUR");

    assertThatIllegalArgumentException()
        .isThrownBy(() -> pricing.price(request(euro, usd("0.00"))))
        .withMessageContaining("EUR");
    assertThatIllegalArgumentException()
        .isThrownBy(() -> pricing.price(request(usd("0.00"), euro)));
  }

  @Test
  void priceLine_badParts_areRefused() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new PriceLine(usd("1.00"), List.of(), 0))
        .withMessageContaining("Quantity");
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new PriceLine(usd("-1.00"), List.of(), 1));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new PriceLine(usd("1.00"), List.of(usd("-0.01")), 1));
    assertThatNullPointerException().isThrownBy(() -> new PriceLine(null, List.of(), 1));
  }

  @Test
  void locationCharges_badParts_areRefused() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new LocationCharges(new BigDecimal("-0.01"), usd("0"), true, usd("0")));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new LocationCharges(new BigDecimal("1.01"), usd("0"), true, usd("0")));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new LocationCharges(BigDecimal.ONE, usd("-1"), true, usd("0")));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new LocationCharges(BigDecimal.ZERO, usd("0"), true, usd("-1")));
    assertThatIllegalArgumentException()
        .isThrownBy(
            () -> new LocationCharges(BigDecimal.ZERO, usd("0"), true, Money.of("0", "EUR")));
    assertThatNullPointerException()
        .isThrownBy(() -> new LocationCharges(null, usd("0"), true, usd("0")));
  }

  @Test
  void pricingRequest_badParts_areRefused() {
    LocationCharges charges = EIGHT_PERCENT;
    PriceLine line = new PriceLine(usd("1.00"), List.of(), 1);

    assertThatIllegalArgumentException()
        .isThrownBy(
            () -> new PricingRequest(List.of(), Fulfillment.PICKUP, charges, usd("0"), usd("0")));
    assertThatIllegalArgumentException()
        .isThrownBy(() ->
            new PricingRequest(List.of(line), Fulfillment.PICKUP, charges, usd("-1"), usd("0")));
    assertThatIllegalArgumentException()
        .isThrownBy(() ->
            new PricingRequest(List.of(line), Fulfillment.PICKUP, charges, usd("0"), usd("-1")));
    assertThatNullPointerException()
        .isThrownBy(() -> new PricingRequest(List.of(line), null, charges, usd("0"), usd("0")));
  }

  @Test
  void records_missingParts_areRefused() {
    Money zero = Money.zero(USD);

    assertThatNullPointerException()
        .isThrownBy(() -> new PriceBreakdown(zero, zero, zero, zero, zero, null));
    assertThatNullPointerException().isThrownBy(() -> new PricedLine(zero, 1, zero, zero, null));
    assertThatNullPointerException().isThrownBy(() -> new PricedOrder(null, List.of()));
  }

  private static PricingRequest request(Money discount, Money tip) {
    return new PricingRequest(
        List.of(new PriceLine(usd("10.00"), List.of(), 1)),
        Fulfillment.PICKUP,
        EIGHT_PERCENT,
        discount,
        tip);
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }
}
