package dev.manish.dishpatch.loyalty.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Table-driven checks of paying with points, expiry and the tier window. */
class ProgramTermsTest {

  @ParameterizedTest(name = "{0}: {6} points on {5} -> at most {7}")
  @CsvSource(
      textBlock =
          """
          # case, block points, block value, minimum, max percent, subtotal after coupon, balance,
          # most points
          share caps it,           100, 5.00, 100, 50,  40.00, 1000, 400
          balance caps it,         100, 5.00, 100, 50,  40.00, 250,  200
          under one block,         100, 5.00, 100, 50,  40.00, 99,   0
          share under one block,   100, 5.00, 100, 50,  9.99,  1000, 0
          exactly one block,       100, 5.00, 100, 50,  10.00, 1000, 100
          over the minimum,        100, 5.00, 300, 50,  40.00, 1000, 400
          under the minimum,       100, 5.00, 300, 50,  40.00, 250,  0
          small blocks,            25,  0.30, 25,  100, 1.00,  1000, 75
          no balance,              100, 5.00, 100, 50,  40.00, 0,    0
          """)
  void maxRedeemable_takesWholeBlocksWithinTheShareAndTheBalance(
      String name,
      int blockPoints,
      BigDecimal blockValue,
      int minimum,
      int maxPercent,
      String subtotal,
      int balance,
      int most) {
    ProgramTerms terms = terms(true, blockPoints, blockValue, minimum, maxPercent);

    assertThat(terms.maxRedeemable(usd(subtotal), balance)).isEqualTo(most);
  }

  @ParameterizedTest(name = "{3} points in blocks of {1}, at least {2}, enabled {0} -> {4} for {5}")
  @CsvSource(
      textBlock =
          """
          # enabled, block, minimum, balance, usable, value at 5.00 a block
          true,  100, 100, 0,   0,   0.00
          true,  100, 100, 99,  0,   0.00
          true,  100, 100, 100, 100, 5.00
          true,  100, 100, 162, 100, 5.00
          true,  100, 100, 200, 200, 10.00
          true,  100, 200, 162, 0,   0.00
          true,  100, 150, 162, 0,   0.00
          true,  100, 150, 262, 200, 10.00
          true,  100, 100, -40, 0,   0.00
          false, 100, 100, 162, 0,   0.00
          """)
  void usable_countsWholeBlocksOnly_andNothingUnderTheMinimum(
      boolean enabled, int block, int minimum, int balance, int usable, String value) {
    ProgramTerms terms = terms(enabled, block, new BigDecimal("5.00"), minimum, 50);

    assertThat(terms.usable(balance)).isEqualTo(usable);
    assertThat(terms.valueOf(usable, 2)).isEqualTo(value);
    assertThat(terms.maxRedeemable(usd("1000.00"), balance))
        .as("what a large order takes")
        .isEqualTo(usable);
  }

  @ParameterizedTest(name = "{1} points of {3} with pay-with-points {0} -> {4}")
  @CsvSource(
      textBlock =
          """
          # enabled, points, minimum, balance, refusal (blank: none), on a 40.00 subtotal
          true,  200,  100, 1000,
          true,  400,  100, 1000,
          false, 200,  100, 1000, LOYALTY_POINTS_DISABLED
          true,  0,    100, 1000, LOYALTY_POINTS_NOT_POSITIVE
          true,  -100, 100, 1000, LOYALTY_POINTS_NOT_POSITIVE
          true,  150,  100, 1000, LOYALTY_POINTS_NOT_IN_BLOCKS
          true,  100,  200, 1000, LOYALTY_POINTS_BELOW_MINIMUM
          true,  300,  100, 200,  LOYALTY_INSUFFICIENT_POINTS
          true,  500,  100, 1000, LOYALTY_POINTS_OVER_LIMIT
          """)
  void redemptionRefusal_checksEachRuleInOrder(
      boolean enabled, int points, int minimum, int balance, LoyaltyErrorCode refusal) {
    ProgramTerms terms = terms(enabled, 100, new BigDecimal("5.00"), minimum, 50);

    assertThat(terms.redemptionRefusal(points, usd("40.00"), balance))
        .isEqualTo(Optional.ofNullable(refusal));
  }

  @ParameterizedTest(name = "{2} points at {0} for {1} in {3} -> {4}")
  @CsvSource(
      textBlock =
          """
          # block points, block value, points, currency, value
          100, 5.00, 300, USD, 15.00
          100, 5.00, 0,   USD, 0.00
          3,   1.00, 1,   USD, 0.33
          3,   1.00, 2,   USD, 0.66
          3,   100,  1,   JPY, 33
          """)
  void valueOf_roundsDownToTheSmallestUnit(
      int blockPoints, BigDecimal blockValue, int points, String currency, String value) {
    ProgramTerms terms = terms(true, blockPoints, blockValue, blockPoints, 50);

    assertThat(terms.valueOf(points, Currency.getInstance(currency)))
        .isEqualTo(Money.of(value, currency));
  }

  @ParameterizedTest(name = "expiry {0} after {1} months from {2} -> {3}")
  @CsvSource(
      textBlock =
          """
          # expiry on, months, last activity, expires (blank: never)
          true,  12, 2027-01-31T10:00:00Z, 2028-01-31T10:00:00Z
          true,  1,  2027-01-31T10:00:00Z, 2027-02-28T10:00:00Z
          false, 12, 2027-01-31T10:00:00Z,
          """)
  void expiresAt_countsCalendarMonthsInUtc(
      boolean enabled, int months, Instant lastActivity, Instant expires) {
    ProgramTerms terms =
        new ProgramTerms(
            BigDecimal.ONE, true, 100, new BigDecimal("5.00"), 100, 50, false, 12, enabled, months);

    assertThat(terms.expiresAt(lastActivity)).isEqualTo(Optional.ofNullable(expires));
  }

  @ParameterizedTest(name = "window {0} months at {1} -> {2}")
  @CsvSource(
      textBlock =
          """
          # window months, now, since (blank: all time)
          12, 2027-03-17T16:00:00Z, 2026-03-17T16:00:00Z
          1,  2027-03-31T16:00:00Z, 2027-02-28T16:00:00Z
          0,  2027-03-17T16:00:00Z,
          """)
  void qualifyingSince_isTheStartOfTheTierWindow(int months, Instant now, Instant since) {
    ProgramTerms terms =
        new ProgramTerms(
            BigDecimal.ONE, true, 100, new BigDecimal("5.00"), 100, 50, true, months, false, 12);

    assertThat(terms.qualifyingSince(now)).isEqualTo(Optional.ofNullable(since));
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      textBlock =
          """
          # case, points per dollar, block points, block value, minimum, max percent, window, expiry
          negative rate,          -1,   100, 5.00, 100, 50,  12,  12
          rate over 1000,         1001, 100, 5.00, 100, 50,  12,  12
          rate with three places, 1.005,100, 5.00, 100, 50,  12,  12
          value with three places,1,    100, 5.005,100, 50,  12,  12
          empty block,            1,    0,   5.00, 100, 50,  12,  12
          free block,             1,    100, 0.00, 100, 50,  12,  12
          minimum under a block,  1,    100, 5.00, 99,  50,  12,  12
          no share,               1,    100, 5.00, 100, 0,   12,  12
          share over all,         1,    100, 5.00, 100, 101, 12,  12
          negative window,        1,    100, 5.00, 100, 50,  -1,  12
          window over ten years,  1,    100, 5.00, 100, 50,  121, 12
          no expiry period,       1,    100, 5.00, 100, 50,  12,  0
          expiry over ten years,  1,    100, 5.00, 100, 50,  12,  121
          """)
  void create_refusesValuesOutsideTheDatabaseLimits(
      String name,
      BigDecimal pointsPerDollar,
      int blockPoints,
      BigDecimal blockValue,
      int minimum,
      int maxPercent,
      int window,
      int expiry) {
    assertThatThrownBy(() ->
            new ProgramTerms(
                pointsPerDollar,
                true,
                blockPoints,
                blockValue,
                minimum,
                maxPercent,
                true,
                window,
                true,
                expiry))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void defaults_matchTheDatabaseDefaults() {
    assertThat(ProgramTerms.DEFAULTS)
        .isEqualTo(
            new ProgramTerms(
                BigDecimal.ONE, true, 100, new BigDecimal("5.00"), 100, 50, false, 12, false, 12));
  }

  private static ProgramTerms terms(
      boolean enabled, int blockPoints, BigDecimal blockValue, int minimum, int maxPercent) {
    return new ProgramTerms(
        BigDecimal.ONE,
        enabled,
        blockPoints,
        blockValue,
        minimum,
        maxPercent,
        false,
        12,
        false,
        12);
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }
}
