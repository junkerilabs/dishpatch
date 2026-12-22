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
  void eachDispute_hasItsOwnIdempotencyKey() {
    assertThat(StripeApplicationFees.idempotencyKey("dp_1")).isEqualTo("dispute-fee-dp_1");
    assertThat(StripeApplicationFees.idempotencyKey("dp_2"))
        .isNotEqualTo(StripeApplicationFees.idempotencyKey("dp_1"));
  }
}
