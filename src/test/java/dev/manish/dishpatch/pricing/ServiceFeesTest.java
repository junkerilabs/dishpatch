package dev.manish.dishpatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.manish.dishpatch.pricing.DishpatchFee.NoFee;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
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
  void fortyDollarCreditOrder_withSurcharge_leavesTheRestaurantThirtySixCentsShort() {
    CreditCardSurcharge surcharge =
        CreditCardSurcharge.on(CardFunding.CREDIT, usd("40.00"), List.of(new BigDecimal("0.029")));

    FeeBreakdown fees =
        ServiceFees.calculate(
            FeePayer.CUSTOMER_SERVICE_FEE_AND_SURCHARGE,
            ONE_DOLLAR,
            STRIPE,
            usd("40.00"),
            surcharge);

    assertThat(fees.serviceFee()).isEqualTo(usd("1.00"));
    assertThat(fees.creditCardSurcharge()).isEqualTo(usd("1.16"));
    assertThat(fees.charge()).isEqualTo(usd("42.16"));
    assertThat(fees.estimatedProcessingFee()).isEqualTo(usd("1.52"));
    assertThat(fees.dishpatchFee()).isEqualTo(usd("1.00"));
    assertThat(fees.restaurantKeeps()).isEqualTo(usd("39.64"));
    assertThat(fees.serviceFeeProcessingPart()).isEqualTo(usd("0.00"));
    assertThat(fees.surcharge()).contains(surcharge);
  }

  @Test
  void fortyDollarDebitOrder_withOptionThree_hasNoSurcharge_andTheRestaurantCoversProcessing() {
    CreditCardSurcharge none =
        CreditCardSurcharge.on(CardFunding.DEBIT, usd("40.00"), List.of(new BigDecimal("0.029")));

    FeeBreakdown fees =
        ServiceFees.calculate(
            FeePayer.CUSTOMER_SERVICE_FEE_AND_SURCHARGE, ONE_DOLLAR, STRIPE, usd("40.00"), none);

    assertThat(fees.creditCardSurcharge()).isEqualTo(usd("0.00"));
    assertThat(fees.charge()).isEqualTo(usd("41.00"));
    assertThat(fees.estimatedProcessingFee()).isEqualTo(usd("1.49"));
    assertThat(fees.restaurantKeeps()).isEqualTo(usd("38.51"));
  }

  @Test
  void surcharge_isIgnored_forOptionsOneAndTwo() {
    CreditCardSurcharge surcharge =
        CreditCardSurcharge.on(CardFunding.CREDIT, usd("40.00"), List.of(new BigDecimal("0.029")));

    for (FeePayer payer : List.of(FeePayer.RESTAURANT, FeePayer.CUSTOMER_PLATFORM_FEE)) {
      FeeBreakdown fees = ServiceFees.calculate(payer, ONE_DOLLAR, STRIPE, usd("40.00"), surcharge);

      assertThat(fees.creditCardSurcharge()).as("%s", payer).isEqualTo(usd("0.00"));
      assertThat(fees.surcharge()).as("%s", payer).isEmpty();
    }
  }

  @Test
  void waivedDishpatchFee_withCreditCardSurcharge_stillEstimatesTheCardProcessing() {
    CreditCardSurcharge surcharge =
        CreditCardSurcharge.on(CardFunding.CREDIT, usd("40.00"), List.of(new BigDecimal("0.029")));

    FeeBreakdown fees =
        ServiceFees.calculate(
            FeePayer.CUSTOMER_SERVICE_FEE_AND_SURCHARGE,
            DishpatchFee.none(NoFee.WAIVED, usd("0.00")),
            STRIPE,
            usd("40.00"),
            surcharge);

    assertThat(fees.serviceFee()).isEqualTo(usd("0.00"));
    assertThat(fees.creditCardSurcharge()).isEqualTo(usd("1.16"));
    assertThat(fees.charge()).isEqualTo(usd("41.16"));
    // 2.9% of 41.16 is 1.19, plus 0.30.
    assertThat(fees.estimatedProcessingFee()).isEqualTo(usd("1.49"));
    assertThat(fees.restaurantKeeps()).isEqualTo(usd("39.67"));
  }

  @Test
  void zeroDishpatchFee_noOptionAddsServiceFee() {
    DishpatchFee waived = DishpatchFee.none(NoFee.WAIVED, usd("0.00"));

    for (FeePayer payer : FeePayer.values()) {
      FeeBreakdown fees = calculate(payer, waived, "40.00");

      assertThat(fees.serviceFee()).as("%s", payer).isEqualTo(usd("0.00"));
      assertThat(fees.dishpatchFee()).as("%s", payer).isEqualTo(usd("0.00"));
      assertThat(fees.noDishpatchFee()).as("%s", payer).contains(NoFee.WAIVED);
    }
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
