package dev.manish.dishpatch.platform.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.platform.PlatformFeeErrorCode;
import dev.manish.dishpatch.platform.domain.ProcessingRate.LocationRef;
import dev.manish.dishpatch.platform.domain.ProcessingRate.RateScope;
import dev.manish.dishpatch.pricing.ProcessingFee;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PlatformFeeRowsTest {

  private static final Instant NOW = Instant.parse("2026-12-21T12:00:00Z");
  private static final Instant LATER = NOW.plus(Duration.ofDays(7));
  private static final UUID OPERATOR = UUID.randomUUID();

  @Test
  void tier_beforeItStarts_canBeCorrected() {
    PlatformFeeTier tier = tier("25.00", "1.00", LATER);

    tier.change(usd("30.00"), Optional.of(usd("1.25")), LATER.plusSeconds(60), NOW);

    assertThat(tier.getFoodSubtotalFrom()).isEqualTo(usd("30.00"));
    assertThat(tier.getDishpatchFee()).contains(usd("1.25"));
    assertThat(tier.getEffectiveFrom()).isEqualTo(LATER.plusSeconds(60));
    assertThat(tier.isInEffect(NOW)).isFalse();
    assertThat(tier.getCreatedBy()).contains(OPERATOR);
  }

  @Test
  void tier_inEffect_isNeverChanged() {
    PlatformFeeTier tier = tier("25.00", "1.00", LATER);

    assertThat(tier.isInEffect(LATER)).isTrue();
    assertRefused(
        () -> tier.change(usd("30.00"), Optional.of(usd("1.25")), LATER.plusSeconds(60), LATER),
        PlatformFeeErrorCode.FEE_ROW_IN_EFFECT);
  }

  @Test
  void tierWithoutFee_isOnlyForOneLocation_goingBackToTheDefault() {
    assertRefused(
        () ->
            new PlatformFeeTier(
                Optional.empty(), usd("0.00"), Optional.empty(), LATER, OPERATOR, NOW),
        PlatformFeeErrorCode.FEE_ROW_INVALID);

    PlatformFeeTier back =
        new PlatformFeeTier(
            Optional.of(new LocationRef(UUID.randomUUID(), UUID.randomUUID())),
            usd("0.00"),
            Optional.empty(),
            LATER,
            OPERATOR,
            NOW);

    assertThat(back.getDishpatchFee()).isEmpty();
    assertThat(back.getLocation()).isPresent();
  }

  @Test
  void rows_neverStartInThePast() {
    assertRefused(
        () -> tier("25.00", "1.00", NOW.minusSeconds(1)),
        PlatformFeeErrorCode.FEE_EFFECTIVE_DATE_PAST);
    PlatformFeeTier tier = tier("25.00", "1.00", LATER);
    assertRefused(
        () -> tier.change(usd("25.00"), Optional.of(usd("1.00")), NOW.minusSeconds(1), NOW),
        PlatformFeeErrorCode.FEE_EFFECTIVE_DATE_PAST);
  }

  @Test
  void tier_amounts_mustBeOneCurrencyAndNotNegative() {
    assertRefused(
        () -> new PlatformFeeTier(usd("25.00"), Money.of("1.00", "CAD"), LATER, OPERATOR, NOW),
        PlatformFeeErrorCode.FEE_ROW_INVALID);
    assertRefused(() -> tier("25.00", "-0.01", LATER), PlatformFeeErrorCode.FEE_ROW_INVALID);
  }

  @Test
  void rate_keepsWhereItApplies_andCanBeCorrectedBeforeItStarts() {
    LocationRef location = new LocationRef(UUID.randomUUID(), UUID.randomUUID());
    ProcessingRate rate =
        new ProcessingRate(
            new RateScope(Optional.of(location), Optional.of("card")),
            fee("0.029", "0.30"),
            LATER,
            OPERATOR,
            NOW);

    rate.change(fee("0.027", "0.25"), LATER, NOW);

    assertThat(rate.getLocation()).contains(location);
    assertThat(rate.getPaymentMethod()).contains("card");
    assertThat(rate.getCurrency()).isEqualTo("USD");
    assertThat(rate.getFee()).isEqualTo(fee("0.027", "0.25"));
    assertRefused(
        () -> rate.change(fee("0.03", "0.30"), LATER.plusSeconds(60), LATER),
        PlatformFeeErrorCode.FEE_ROW_IN_EFFECT);
  }

  @Test
  void rate_withTooManyPlacesOrAnotherCurrency_isRefused() {
    RateScope platform = new RateScope(Optional.empty(), Optional.empty());
    assertRefused(
        () -> new ProcessingRate(platform, fee("0.029001", "0.30"), LATER, OPERATOR, NOW),
        PlatformFeeErrorCode.FEE_ROW_INVALID);
    ProcessingRate rate = new ProcessingRate(platform, fee("0.029", "0.30"), LATER, OPERATOR, NOW);
    assertRefused(
        () ->
            rate.change(
                new ProcessingFee(new BigDecimal("0.029"), Money.of("0.30", "CAD")), LATER, NOW),
        PlatformFeeErrorCode.FEE_ROW_INVALID);
  }

  @Test
  void rateScope_paymentMethod_mustHaveOneToFortyCharacters() {
    assertRefused(
        () -> new RateScope(Optional.empty(), Optional.of(" ")),
        PlatformFeeErrorCode.FEE_ROW_INVALID);
    assertRefused(
        () -> new RateScope(Optional.empty(), Optional.of("x".repeat(41))),
        PlatformFeeErrorCode.FEE_ROW_INVALID);
  }

  private static PlatformFeeTier tier(String from, String fee, Instant start) {
    return new PlatformFeeTier(usd(from), usd(fee), start, OPERATOR, NOW);
  }

  private static ProcessingFee fee(String rate, String fixed) {
    return new ProcessingFee(new BigDecimal(rate), usd(fixed));
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }

  private static void assertRefused(Runnable action, PlatformFeeErrorCode code) {
    assertThatThrownBy(action::run)
        .isInstanceOfSatisfying(
            DomainException.class, refused -> assertThat(refused.code()).isEqualTo(code));
  }
}
