package dev.manish.dishpatch.coupon.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import dev.manish.dishpatch.coupon.CouponErrorCode;
import dev.manish.dishpatch.coupon.CouponQuote;
import dev.manish.dishpatch.coupon.infrastructure.CouponRedemptionRepository;
import dev.manish.dishpatch.coupon.infrastructure.CouponRepository;
import dev.manish.dishpatch.coupon.infrastructure.CouponUses;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Reserving a coupon use refuses a zero discount before any counter moves (BR-024). */
class CouponReservationsTest {

  @Test
  void reserve_zeroDiscount_isRefusedAndSpendsNoUse() {
    CouponRepository coupons = mock(CouponRepository.class);
    CouponRedemptionRepository redemptions = mock(CouponRedemptionRepository.class);
    CouponUses uses = mock(CouponUses.class);
    CouponReservations reservations = new CouponReservations(coupons, redemptions, uses);

    assertThatThrownBy(() ->
            reservations.reserve(
                new CouponQuote(UUID.randomUUID(), 0, "SAVE2", Money.of("0.00", "USD")),
                UUID.randomUUID(),
                Optional.empty()))
        .isInstanceOfSatisfying(
            DomainException.class,
            error -> assertThat(error.code()).isEqualTo(CouponErrorCode.COUPON_NO_DISCOUNT));
    verifyNoInteractions(coupons, redemptions, uses);
  }
}
