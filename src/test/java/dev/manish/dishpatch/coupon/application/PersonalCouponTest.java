package dev.manish.dishpatch.coupon.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.coupon.CouponCheck;
import dev.manish.dishpatch.coupon.CouponErrorCode;
import dev.manish.dishpatch.coupon.CouponLine;
import dev.manish.dishpatch.coupon.PersonalCoupons.Gift;
import dev.manish.dishpatch.coupon.PersonalCoupons.PersonalOffer;
import dev.manish.dishpatch.coupon.domain.Coupon;
import dev.manish.dishpatch.coupon.infrastructure.CouponRepository;
import dev.manish.dishpatch.coupon.infrastructure.CouponUses;
import dev.manish.dishpatch.coupon.infrastructure.GuestCoupons;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** A code for one guest (KAN-515): who it works for, and what it says to anybody else. */
class PersonalCouponTest {

  private static final Instant NOW = Instant.parse("2027-01-04T15:00:00Z");
  private static final UUID DISH = UUID.randomUUID();

  private final CouponRepository coupons = mock(CouponRepository.class);
  private final PersonalCouponCodes codes =
      new PersonalCouponCodes(coupons, mock(GuestCoupons.class));
  private final CouponValidation validation =
      new CouponValidation(coupons, mock(CouponUses.class), Clock.fixed(NOW, ZoneOffset.UTC));

  @BeforeEach
  void saveWhatComes() {
    when(coupons.saveAndFlush(any(Coupon.class))).thenAnswer(call -> call.getArgument(0));
  }

  @Test
  void codes_areShortAndNeverTheSame() {
    Set<String> made = new HashSet<>();
    for (int i = 0; i < 200; i++) {
      made.add(codes.give(offer(new Gift.PercentOff(BigDecimal.TEN))).code());
    }
    assertThat(made).hasSize(200).allMatch(code -> code.matches("[2-9A-HJ-NP-Z]{8}"));
  }

  @Test
  void code_worksForItsGuest_andBeforeAnyoneTypedAnAddress() {
    give(new Gift.AmountOff(new BigDecimal("5.00")));
    assertThat(validation.check(check("Guest@Example.com ", DISH)).discount())
        .isEqualTo(Money.of("5.00", "USD"));
    assertThat(validation.check(check(null, DISH)).guestEmail()).contains("guest@example.com");
    refused(check("other@example.com", DISH), CouponErrorCode.COUPON_NOT_FOR_GUEST);
  }

  @Test
  void freeDish_thatIsNotInTheOrder_isAskedForKindly() {
    give(new Gift.FreeDish(DISH));
    assertThat(validation.check(check("guest@example.com", DISH)).discount())
        .isEqualTo(Money.of("20.00", "USD"));
    assertThatThrownBy(() -> validation.check(check("guest@example.com", UUID.randomUUID())))
        .isInstanceOf(DomainException.class)
        .hasMessageContaining("Add the free dish")
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(CouponErrorCode.COUPON_NO_DISCOUNT);
  }

  private void refused(CouponCheck check, CouponErrorCode code) {
    assertThatThrownBy(() -> validation.check(check))
        .isInstanceOf(DomainException.class)
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(code);
  }

  private void give(Gift gift) {
    codes.give(offer(gift));
    ArgumentCaptor<Coupon> saved = ArgumentCaptor.forClass(Coupon.class);
    verify(coupons).saveAndFlush(saved.capture());
    when(coupons.findByCode("CODE")).thenReturn(Optional.of(saved.getValue()));
  }

  private static PersonalOffer offer(Gift gift) {
    return new PersonalOffer(
        "guest@example.com",
        "Automatic email: BIRTHDAY",
        gift,
        Optional.empty(),
        NOW,
        NOW.plus(Duration.ofDays(14)));
  }

  private static CouponCheck check(String email, UUID item) {
    Money twenty = Money.of("20.00", "USD");
    Money four = Money.of("4.00", "USD");
    return new CouponCheck(
        "CODE",
        UUID.randomUUID(),
        Optional.empty(),
        false,
        List.of(
            new CouponLine(item, UUID.randomUUID(), twenty, twenty),
            new CouponLine(UUID.randomUUID(), UUID.randomUUID(), four, four)),
        Optional.ofNullable(email));
  }
}
