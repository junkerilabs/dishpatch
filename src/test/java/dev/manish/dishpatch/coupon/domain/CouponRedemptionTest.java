package dev.manish.dishpatch.coupon.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class CouponRedemptionTest {

  private final UUID coupon = UUID.randomUUID();

  @Test
  void reserve_holdsUse_thatPaymentKeeps() {
    CouponRedemption redemption = CouponRedemption.reserve(coupon, UUID.randomUUID(), null);

    assertThat(redemption.getStatus()).isEqualTo(RedemptionStatus.RESERVED);
    assertThat(redemption.getCouponId()).isEqualTo(coupon);
    assertThat(redemption.markUsed()).isTrue();
    assertThat(redemption.markUsed()).isFalse();
    assertThat(redemption.getStatus()).isEqualTo(RedemptionStatus.USED);
  }

  @Test
  void release_givesTheUseBackOnce() {
    CouponRedemption redemption =
        CouponRedemption.reserve(coupon, UUID.randomUUID(), UUID.randomUUID());

    assertThat(redemption.release()).isTrue();
    assertThat(redemption.release()).isFalse();
    assertThat(redemption.markUsed()).isFalse();
    assertThat(redemption.getStatus()).isEqualTo(RedemptionStatus.RELEASED);
  }
}
