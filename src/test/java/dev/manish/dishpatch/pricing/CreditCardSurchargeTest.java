package dev.manish.dishpatch.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The credit card surcharge (KAN-238): credit cards only, at the lowest of the caps, on the food
 * subtotal after discounts, rounded half up to the cent.
 */
class CreditCardSurchargeTest {

  private static final BigDecimal PROCESSING = new BigDecimal("0.029");
  private static final BigDecimal NETWORK = new BigDecimal("0.03");

  @Test
  void creditCard_paysTheProcessingRate_whenItIsTheLowestCap() {
    CreditCardSurcharge surcharge =
        CreditCardSurcharge.on(CardFunding.CREDIT, usd("40.00"), List.of(PROCESSING, NETWORK));

    assertThat(surcharge.rate()).isEqualByComparingTo("0.029");
    assertThat(surcharge.base()).isEqualTo(usd("40.00"));
    assertThat(surcharge.amount()).isEqualTo(usd("1.16"));
    assertThat(surcharge.funding()).isEqualTo(CardFunding.CREDIT);
  }

  @ParameterizedTest
  @CsvSource({
    // processing, network, state, cost of acceptance, expected rate
    "0.035, 0.03, , , 0.03", // the networks' cap
    "0.029, 0.03, 0.02, , 0.02", // a state cap such as Oklahoma's
    "0.029, 0.03, , 0.0275, 0.0275", // the restaurant's cost of acceptance
    "0.029, 0.03, 0.02, 0.015, 0.015" // all four: the lowest wins
  })
  void rate_isTheLowestCap(
      String processing, String network, String state, String cost, String expected) {
    List<BigDecimal> caps =
        Arrays.asList(
            new BigDecimal(processing),
            new BigDecimal(network),
            state == null ? null : new BigDecimal(state),
            cost == null ? null : new BigDecimal(cost));

    assertThat(CreditCardSurcharge.on(CardFunding.CREDIT, usd("40.00"), caps).rate())
        .isEqualByComparingTo(expected);
  }

  @ParameterizedTest
  @CsvSource({"10.05, 0.29", "10.17, 0.29", "10.18, 0.30", "0.01, 0.00", "123.45, 3.58"})
  void amount_roundsHalfUpToTheCent(String base, String expected) {
    assertThat(CreditCardSurcharge.on(CardFunding.CREDIT, usd(base), List.of(PROCESSING)).amount())
        .isEqualTo(usd(expected));
  }

  @ParameterizedTest
  @EnumSource(
      value = CardFunding.class,
      names = {"DEBIT", "PREPAID", "UNKNOWN"})
  void anyCardButCredit_paysNoSurcharge(CardFunding funding) {
    CreditCardSurcharge surcharge = CreditCardSurcharge.on(funding, usd("40.00"), List.of(NETWORK));

    assertThat(surcharge.amount()).isEqualTo(usd("0.00"));
    assertThat(surcharge.rate()).isZero();
    assertThat(surcharge.funding()).isEqualTo(funding);
  }

  @Test
  void zeroBase_paysNoSurcharge() {
    assertThat(CreditCardSurcharge.on(CardFunding.CREDIT, usd("0.00"), List.of(NETWORK)).amount())
        .isEqualTo(usd("0.00"));
  }

  @Test
  void none_isZero() {
    CreditCardSurcharge none = CreditCardSurcharge.none(usd("40.00"));

    assertThat(none.amount()).isEqualTo(usd("0.00"));
    assertThat(none.funding()).isEqualTo(CardFunding.UNKNOWN);
  }

  @Test
  void surcharge_needsCap() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> CreditCardSurcharge.on(CardFunding.CREDIT, usd("40.00"), List.of()));
  }

  @ParameterizedTest
  @CsvSource({"credit, CREDIT", "CREDIT, CREDIT", "debit, DEBIT", "prepaid, PREPAID", "x, UNKNOWN"})
  void funding_isReadFromStripe(String stripe, CardFunding expected) {
    assertThat(CardFunding.fromStripe(stripe)).isEqualTo(expected);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"unknown"})
  void unknownFunding_isUnknown(String stripe) {
    assertThat(CardFunding.fromStripe(stripe)).isEqualTo(CardFunding.UNKNOWN);
    assertThat(CardFunding.fromStripe(stripe).surchargeable()).isFalse();
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }

  @Test
  void disclosure_givesTheRateAndThatDebitAndPrepaidPayNone() {
    assertThat(CreditCardSurcharge.disclosure(new BigDecimal("0.0290")))
        .isEqualTo(
            "A 2.9% surcharge is added to credit card payments. It is not greater than our cost of"
                + " accepting credit cards. Debit and prepaid cards are not surcharged.");
    assertThat(CreditCardSurcharge.disclosure(new BigDecimal("0.03"))).startsWith("A 3% surcharge");
  }
}
