package dev.manish.dishpatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.ScenarioColumns;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.aggregator.ArgumentsAccessor;
import org.junit.jupiter.params.provider.CsvFileSource;

/**
 * Runs the golden pricing, tax, tip and delivery fee scenarios (KAN-191) against the calculator.
 */
class OrderPricingScenarioTest {

  private static final Currency USD = Currency.getInstance("USD");
  private static final String LINE_ITEMS = "/scenarios/pricing/line-items.csv";
  private static final String ORDER_TOTALS = "/scenarios/pricing/order-totals.csv";
  private static final String ORDER_QUOTES = "/scenarios/pricing/order-quotes.csv";
  private static final String ORDER_QUOTES_CORRECTED =
      "/scenarios/pricing/order-quotes-corrected.csv";
  private static final String STAFF_DISCOUNTS = "/scenarios/pricing/staff-discounts.csv";
  private static final String TAX = "/scenarios/tax/tax.csv";
  private static final String TIPS = "/scenarios/tips/tips.csv";
  private static final String TIPS_CORRECTED = "/scenarios/tips/tips-corrected.csv";
  private static final String DELIVERY_FEES = "/scenarios/delivery-fees/delivery-fees.csv";

  private final OrderPricing pricing = new OrderPricing();

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = LINE_ITEMS, numLinesToSkip = 1)
  void lineItems(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(LINE_ITEMS);
    List<Money> modifiers =
        columns.find(row, "modifier_prices").stream()
            .flatMap(cell -> Arrays.stream(cell.split(";")))
            .map(OrderPricingScenarioTest::usd)
            .toList();
    PriceLine line =
        new PriceLine(
            usd(columns.get(row, "item_price")),
            modifiers,
            Integer.parseInt(columns.get(row, "quantity")));

    assertThat(line.unitPrice()).isEqualTo(usd(columns.get(row, "expected_unit_price")));
    assertThat(line.lineTotal()).isEqualTo(usd(columns.get(row, "expected_line_total")));
  }

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = ORDER_TOTALS, numLinesToSkip = 1)
  void orderTotals(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(ORDER_TOTALS);
    PriceBreakdown breakdown =
        new PriceBreakdown(
            usd(columns.get(row, "subtotal")),
            usd(columns.get(row, "discount")),
            usd(columns.get(row, "tax")),
            usd(columns.get(row, "restaurant_fee")),
            usd(columns.get(row, "delivery_fee")),
            usd(columns.get(row, "tip")));

    assertThat(breakdown.total()).isEqualTo(usd(columns.get(row, "expected_total")));
  }

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = ORDER_QUOTES, numLinesToSkip = 1)
  void orderQuotes(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(ORDER_QUOTES);
    assumeTrue("keep".equals(columns.get(row, "verdict")));
    assertQuote(columns, row);
  }

  @Tag("corrected-expectation")
  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = ORDER_QUOTES_CORRECTED, numLinesToSkip = 1)
  void orderQuotesCorrectedByDecisionLog(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(ORDER_QUOTES_CORRECTED);
    assertThat(columns.get(row, "verdict")).isEqualTo("fix");
    assertQuote(columns, row);
  }

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = TAX, numLinesToSkip = 1)
  void tax(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(TAX);

    Money tax =
        pricing.tax(
            usd(columns.get(row, "subtotal")), new BigDecimal(columns.get(row, "tax_rate")));

    assertThat(tax).isEqualTo(usd(columns.get(row, "expected_tax")));
  }

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = TIPS, numLinesToSkip = 1)
  void tips(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(TIPS);
    assumeTrue("keep".equals(columns.get(row, "verdict")));
    assertTip(columns, row);
  }

  @Tag("corrected-expectation")
  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = TIPS_CORRECTED, numLinesToSkip = 1)
  void tipsCorrectedByDecisionLog(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(TIPS_CORRECTED);
    assertThat(columns.get(row, "verdict")).isEqualTo("fix");
    assertTip(columns, row);
  }

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = DELIVERY_FEES, numLinesToSkip = 1)
  void deliveryFees(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(DELIVERY_FEES);
    LocationCharges charges =
        new LocationCharges(
            BigDecimal.ZERO,
            Money.zero(USD),
            Boolean.parseBoolean(columns.get(row, "location_accepts_delivery")),
            usd(columns.get(row, "location_delivery_fee")));
    PricingRequest request =
        new PricingRequest(
            List.of(new PriceLine(usd("10.00"), List.of(), 1)),
            fulfillment(columns.get(row, "fulfillment")),
            charges,
            Money.zero(USD),
            Money.zero(USD));

    String outcome = columns.get(row, "outcome");
    if ("ACCEPTED".equals(outcome)) {
      assertThat(pricing.price(request).breakdown().deliveryFee())
          .isEqualTo(usd(columns.get(row, "expected_delivery_fee")));
    } else {
      assertRejected(() -> pricing.price(request), outcome);
    }
  }

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = STAFF_DISCOUNTS, numLinesToSkip = 1)
  void staffDiscounts(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(STAFF_DISCOUNTS);
    Money subtotal = usd(columns.get(row, "subtotal"));
    Money coupon =
        columns
            .find(row, "store_coupon_discount")
            .map(OrderPricingScenarioTest::usd)
            .orElse(Money.zero(USD));
    StaffDiscount discount =
        new StaffDiscount(
            StaffDiscount.Unit.valueOf(columns.get(row, "unit")),
            new BigDecimal(columns.get(row, "value")));

    Money off = pricing.staffDiscount(discount, subtotal.minus(coupon));

    assertThat(off).isEqualTo(usd(columns.get(row, "expected_staff_discount")));
    PriceBreakdown breakdown =
        pricing
            .price(
                new PricingRequest(
                    List.of(new PriceLine(subtotal, List.of(), 1)),
                    Fulfillment.FOR_HERE,
                    new LocationCharges(
                        new BigDecimal(columns.get(row, "tax_rate")),
                        usd(columns.get(row, "restaurant_fee")),
                        false,
                        Money.zero(USD)),
                    coupon.plus(off),
                    Money.zero(USD)))
            .breakdown();
    assertThat(breakdown.tax()).isEqualTo(usd(columns.get(row, "expected_tax")));
    assertThat(breakdown.total()).isEqualTo(usd(columns.get(row, "expected_total")));
  }

  private void assertQuote(ScenarioColumns columns, ArgumentsAccessor row) {
    LocationCharges charges =
        new LocationCharges(
            new BigDecimal(columns.get(row, "tax_rate")),
            usd(columns.get(row, "restaurant_fee")),
            true,
            usd(columns.get(row, "location_delivery_fee")));
    PricingRequest request =
        new PricingRequest(
            List.of(new PriceLine(usd(columns.get(row, "subtotal")), List.of(), 1)),
            fulfillment(columns.get(row, "fulfillment")),
            charges,
            columns
                .find(row, "store_coupon_discount")
                .map(OrderPricingScenarioTest::usd)
                .orElse(Money.zero(USD)),
            usd(columns.get(row, "tip")));

    PriceBreakdown breakdown = pricing.price(request).breakdown();

    assertThat(breakdown.tax()).isEqualTo(usd(columns.get(row, "expected_tax")));
    assertThat(breakdown.deliveryFee()).isEqualTo(usd(columns.get(row, "expected_delivery_fee")));
    assertThat(breakdown.total()).isEqualTo(usd(columns.get(row, "expected_total")));
  }

  private void assertTip(ScenarioColumns columns, ArgumentsAccessor row) {
    String outcome = columns.get(row, "outcome");
    // A missing tip counts as zero; the caller supplies that default before pricing.
    BigDecimal sent = columns.find(row, "tip").map(BigDecimal::new).orElse(BigDecimal.ZERO);
    if ("ACCEPTED".equals(outcome)) {
      assertThat(pricing.tip(sent, USD)).isEqualTo(usd(columns.get(row, "expected_tip")));
    } else {
      assertRejected(() -> pricing.tip(sent, USD), outcome);
    }
  }

  private static void assertRejected(Runnable call, String outcome) {
    PricingErrorCode expected = PricingErrorCode.valueOf(outcome.substring("REJECTED_".length()));
    assertThatExceptionOfType(DomainException.class)
        .isThrownBy(call::run)
        .satisfies(e -> assertThat(e.code()).isEqualTo(expected));
  }

  private static Fulfillment fulfillment(String cell) {
    return Fulfillment.valueOf(cell.toUpperCase(Locale.ROOT));
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }
}
