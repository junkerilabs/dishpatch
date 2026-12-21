package dev.manish.dishpatch.coupon.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.Money;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CouponRedemptionTest {

  private static final Money TWO = Money.of("2.00", "USD");
  private static final UUID CUSTOMER = UUID.randomUUID();

  private final UUID coupon = UUID.randomUUID();

  @Test
  void reserve_holdsUse_thatPaymentKeeps() {
    CouponRedemption redemption = CouponRedemption.reserve(coupon, UUID.randomUUID(), null, TWO);

    assertThat(redemption.getStatus()).isEqualTo(RedemptionStatus.RESERVED);
    assertThat(redemption.getCouponId()).isEqualTo(coupon);
    assertThat(redemption.getOrderId()).isNotNull();
    assertThat(redemption.getCustomerId()).isEmpty();
    assertThat(redemption.getDiscount()).isEqualTo(TWO);
    assertThat(redemption.markUsed()).isTrue();
    assertThat(redemption.markUsed()).isFalse();
    assertThat(redemption.getStatus()).isEqualTo(RedemptionStatus.USED);
  }

  @Test
  void release_givesTheUseBackOnce() {
    CouponRedemption redemption =
        CouponRedemption.reserve(coupon, UUID.randomUUID(), CUSTOMER, TWO);

    assertThat(redemption.getCustomerId()).contains(CUSTOMER);
    assertThat(redemption.release()).isTrue();
    assertThat(redemption.release()).isFalse();
    assertThat(redemption.markUsed()).isFalse();
    assertThat(redemption.getStatus()).isEqualTo(RedemptionStatus.RELEASED);
  }
}
