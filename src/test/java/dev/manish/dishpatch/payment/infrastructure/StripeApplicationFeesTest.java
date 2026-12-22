package dev.manish.dishpatch.payment.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class StripeApplicationFeesTest {

  @Test
  void remaining_isTheFeeLessWhatWasReturned_neverBelowZero() {
    assertThat(StripeApplicationFees.remaining(100L, null)).isEqualTo(100);
    assertThat(StripeApplicationFees.remaining(100L, 37L)).isEqualTo(63);
    assertThat(StripeApplicationFees.remaining(100L, 100L)).isZero();
    assertThat(StripeApplicationFees.remaining(100L, 120L)).isZero();
    assertThat(StripeApplicationFees.remaining(null, null)).isZero();
  }

  @Test
  void share_isTheFeeTimesTheRefundedPart_roundedHalfUp() {
    assertThat(StripeApplicationFees.share(100L, 1000, 4000)).isEqualTo(25);
    assertThat(StripeApplicationFees.share(100L, 1063, 4000)).isEqualTo(27);
    assertThat(StripeApplicationFees.share(100L, 4000, 4000)).isEqualTo(100);
    assertThat(StripeApplicationFees.share(100L, 5000, 4000)).isEqualTo(100);
    assertThat(StripeApplicationFees.share(253L, 1, 4253)).isZero();
    assertThat(StripeApplicationFees.share(100L, 1000, 0)).isZero();
    assertThat(StripeApplicationFees.share(null, 1000, 4000)).isZero();
  }
}
