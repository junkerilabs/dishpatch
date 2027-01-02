package dev.manish.dishpatch.coupon.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CouponRedemptionTest {

  private static final Money TWO = Money.of("2.00", "USD");
  private static final UUID CUSTOMER = UUID.randomUUID();
  private static final CouponOffer TWO_OFF = offer("2.00");

  private final UUID coupon = UUID.randomUUID();

  @Test
  void reserve_holdsUse_thatPaymentKeeps() {
    CouponRedemption redemption =
        CouponRedemption.reserve(coupon, UUID.randomUUID(), null, TWO, TWO_OFF);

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
        CouponRedemption.reserve(coupon, UUID.randomUUID(), CUSTOMER, TWO, TWO_OFF);

    assertThat(redemption.getCustomerId()).contains(CUSTOMER);
    assertThat(redemption.release()).isTrue();
    assertThat(redemption.release()).isFalse();
    assertThat(redemption.markUsed()).isFalse();
    assertThat(redemption.getStatus()).isEqualTo(RedemptionStatus.RELEASED);
  }

  @Test
  void anotherUse_bringsWhatTheCouponGivesByThen() {
    CouponRedemption redemption =
        CouponRedemption.reserve(coupon, UUID.randomUUID(), CUSTOMER, TWO, TWO_OFF);
    assertThat(redemption.getOffer()).contains(TWO_OFF);
    redemption.release();

    redemption.reserveAgain(coupon, CUSTOMER, Money.of("3.00", "USD"), offer("3.00"));

    assertThat(redemption.getOffer()).contains(offer("3.00"));
  }

  private static CouponOffer offer(String amountOff) {
    return new CouponOffer(
        new CouponTerms(
            CouponType.FIXED_AMOUNT,
            null,
            new BigDecimal(amountOff),
            null,
            null,
            null,
            null,
            Instant.EPOCH,
            null,
            null,
            null,
            false),
        CouponScopes.OPEN);
  }
}
