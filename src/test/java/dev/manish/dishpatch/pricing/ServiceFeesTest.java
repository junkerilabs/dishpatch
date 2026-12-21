package dev.manish.dishpatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.manish.dishpatch.pricing.DishpatchFee.NoFee;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The service fee for the three fee-payer options (KAN-218), on the plan's $40.00 example and on
 * every base total from 1 cent to $1,000.
 */
class ServiceFeesTest {

  /** Stripe's US card price, as configured; the calculator never holds it. */
  private static final ProcessingFee STRIPE =
      new ProcessingFee(new BigDecimal("0.029"), usd("0.30"));

  private static final DishpatchFee ONE_DOLLAR = DishpatchFee.of(usd("1.00"));

  @Test
  void fortyDollarOrder_restaurantAbsorbsEverything() {
    FeeBreakdown fees = calculate(FeePayer.RESTAURANT, ONE_DOLLAR, "40.00");

    assertThat(fees.serviceFee()).isEqualTo(usd("0.00"));
    assertThat(fees.charge()).isEqualTo(usd("40.00"));
    assertThat(fees.dishpatchFee()).isEqualTo(usd("1.00"));
    assertThat(fees.estimatedProcessingFee()).isEqualTo(usd("1.46"));
    assertThat(fees.restaurantKeeps()).isEqualTo(usd("37.54"));
    assertThat(fees.serviceFeeDishpatchPart()).isEqualTo(usd("0.00"));
    assertThat(fees.serviceFeeProcessingPart()).isEqualTo(usd("0.00"));
  }

  @Test
  void fortyDollarOrder_customerPaysTheDishpatchFee() {
    FeeBreakdown fees = calculate(FeePayer.CUSTOMER_PLATFORM_FEE, ONE_DOLLAR, "40.00");

    assertThat(fees.serviceFee()).isEqualTo(usd("1.00"));
    assertThat(fees.charge()).isEqualTo(usd("41.00"));
    assertThat(fees.estimatedProcessingFee()).isEqualTo(usd("1.49"));
    assertThat(fees.restaurantKeeps()).isEqualTo(usd("38.51"));
    assertThat(fees.serviceFeeDishpatchPart()).isEqualTo(usd("1.00"));
    assertThat(fees.serviceFeeProcessingPart()).isEqualTo(usd("0.00"));
  }

  @Test
  void fortyDollarOrder_customerPaysEverything_isTwoFiftyThree() {
    FeeBreakdown fees = calculate(FeePayer.CUSTOMER_ALL, ONE_DOLLAR, "40.00");

    assertThat(fees.serviceFee()).isEqualTo(usd("2.53"));
    assertThat(fees.charge()).isEqualTo(usd("42.53"));
    assertThat(fees.estimatedProcessingFee()).isEqualTo(usd("1.53"));
    assertThat(fees.dishpatchFee()).isEqualTo(usd("1.00"));
    assertThat(fees.restaurantKeeps()).isEqualTo(usd("40.00"));
    assertThat(fees.serviceFeeDishpatchPart()).isEqualTo(usd("1.00"));
    assertThat(fees.serviceFeeProcessingPart()).isEqualTo(usd("1.53"));
  }

  @ParameterizedTest
  @CsvSource({"10.00, 0.75, 1.38", "25.00, 1.00, 2.09", "80.00, 1.50, 4.24", "123.45, 1.50, 5.54"})
  void customerPaysEverything_matchesThePlansTable(String base, String fee, String expected) {
    FeeBreakdown fees = calculate(FeePayer.CUSTOMER_ALL, DishpatchFee.of(usd(fee)), base);

    assertThat(fees.serviceFee()).isEqualTo(usd(expected));
    assertThat(fees.restaurantKeeps()).isEqualTo(usd(base));
  }

  @Test
  void customerPaysEverything_leavesTheRestaurantWhole_withTheSmallestFee_forEveryBaseTotal() {
    for (long base = 1; base <= 100_000; base++) {
      FeeBreakdown fees = calculate(FeePayer.CUSTOMER_ALL, ONE_DOLLAR, cents(base));
      long online = minor(fees.serviceFee());

      assertThat(fees.restaurantKeeps()).as("base %d", base).isEqualTo(usd(cents(base)));
      assertThat(online - 1 - stripeOn(base + online - 1))
          .as("a cent less still covers at base %d", base)
          .isLessThan(100);
    }
  }

  @Test
  void zeroDishpatchFee_restaurantAndCustomerFeeOptionsAddNothing_optionThreeCoversStripeOnly() {
    DishpatchFee waived = DishpatchFee.none(NoFee.WAIVED, usd("0.00"));

    assertThat(calculate(FeePayer.RESTAURANT, waived, "40.00").serviceFee()).isEqualTo(usd("0.00"));
    assertThat(calculate(FeePayer.CUSTOMER_PLATFORM_FEE, waived, "40.00").serviceFee())
        .isEqualTo(usd("0.00"));
    FeeBreakdown all = calculate(FeePayer.CUSTOMER_ALL, waived, "40.00");
    assertThat(all.dishpatchFee()).isEqualTo(usd("0.00"));
    assertThat(all.noDishpatchFee()).contains(NoFee.WAIVED);
    assertThat(all.serviceFee()).isEqualTo(usd("1.50"));
    assertThat(all.restaurantKeeps()).isEqualTo(usd("40.00"));
  }

  @ParameterizedTest
  @EnumSource(FeePayer.class)
  void cashAndZeroTotalOrders_haveNoFeesAndNoCharge(FeePayer payer) {
    FeeBreakdown cash = calculate(payer, DishpatchFee.none(NoFee.CASH, usd("0.00")), "40.00");
    FeeBreakdown free = calculate(payer, ONE_DOLLAR, "0.00");

    for (FeeBreakdown fees : new FeeBreakdown[] {cash, free}) {
      assertThat(fees.serviceFee()).isEqualTo(usd("0.00"));
      assertThat(fees.dishpatchFee()).isEqualTo(usd("0.00"));
      assertThat(fees.estimatedProcessingFee()).isEqualTo(usd("0.00"));
    }
    assertThat(cash.noDishpatchFee()).contains(NoFee.CASH);
  }

  @Test
  void smallOrder_restaurantAbsorbingFees_capsTheDishpatchFeeAtTheRestaurantsShare() {
    FeeBreakdown fees = calculate(FeePayer.RESTAURANT, DishpatchFee.of(usd("0.75")), "1.00");

    assertThat(fees.estimatedProcessingFee()).isEqualTo(usd("0.33"));
    assertThat(fees.dishpatchFee()).isEqualTo(usd("0.67"));
    assertThat(fees.restaurantKeeps()).isEqualTo(usd("0.00"));
  }

  @ParameterizedTest
  @EnumSource(FeePayer.class)
  void everyOption_neverLeavesTheRestaurantBelowZero_andKeepsTheFeeBelowTheCharge(FeePayer payer) {
    for (long base = 50; base <= 5_000; base += 7) {
      FeeBreakdown fees = calculate(payer, DishpatchFee.of(usd("2.00")), cents(base));

      assertThat(fees.restaurantKeeps().isNegative()).as("base %d", base).isFalse();
      assertThat(minor(fees.dishpatchFee())).isLessThan(minor(fees.charge()));
    }
  }

  @Test
  void amountsInAnotherCurrency_areRefused() {
    assertThatIllegalArgumentException()
        .isThrownBy(() ->
            ServiceFees.calculate(
                FeePayer.RESTAURANT, ONE_DOLLAR, STRIPE, Money.of("40.00", "CAD")));
  }

  private static FeeBreakdown calculate(FeePayer payer, DishpatchFee fee, String base) {
    return ServiceFees.calculate(payer, fee, STRIPE, usd(base));
  }

  private static long stripeOn(long charge) {
    return new BigDecimal("0.029")
            .multiply(BigDecimal.valueOf(charge))
            .setScale(0, RoundingMode.HALF_UP)
            .longValueExact()
        + 30;
  }

  private static long minor(Money money) {
    return money.amount().movePointRight(2).longValueExact();
  }

  private static String cents(long minorUnits) {
    return BigDecimal.valueOf(minorUnits, 2).toPlainString();
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }
}
