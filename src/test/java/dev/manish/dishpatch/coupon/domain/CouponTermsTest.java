package dev.manish.dishpatch.coupon.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import dev.manish.dishpatch.coupon.CouponErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.assertj.core.api.ThrowableTypeAssert;
import org.junit.jupiter.api.Test;

class CouponTermsTest {

  private static final Instant FROM = Instant.parse("2027-01-01T00:00:00Z");
  private static final BigDecimal TWO = new BigDecimal("2.00");

  @Test
  void create_refusesTermsThatDoNotFitTheType() {
    assertInvalid().isThrownBy(() -> terms(CouponType.PERCENTAGE, null, TWO, null, null));
    assertInvalid()
        .isThrownBy(() -> terms(CouponType.FIXED_AMOUNT, BigDecimal.TEN, null, null, null));
    assertInvalid().isThrownBy(() -> terms(CouponType.SPEND_X_GET_Y, null, TWO, null, null));
    assertInvalid()
        .isThrownBy(() -> terms(CouponType.FREE_ITEM, null, TWO, null, UUID.randomUUID()));
  }

  @Test
  void create_acceptsEachTypeWithItsOwnTerms() {
    assertThat(terms(CouponType.PERCENTAGE, BigDecimal.TEN, null, null, null).type())
        .isEqualTo(CouponType.PERCENTAGE);
    assertThat(terms(CouponType.SPEND_X_GET_Y, null, TWO, BigDecimal.TEN, null).minimumSpend())
        .isEqualTo(BigDecimal.TEN);
    assertThat(terms(CouponType.FREE_ITEM, null, null, null, UUID.randomUUID()).freeItemId())
        .isNotNull();
  }

  @Test
  void create_keepsThePercentageInRange() {
    assertInvalid()
        .isThrownBy(() -> terms(CouponType.PERCENTAGE, new BigDecimal("-1"), null, null, null));
    assertInvalid()
        .isThrownBy(() -> terms(CouponType.PERCENTAGE, new BigDecimal("100.01"), null, null, null));
  }

  @Test
  void create_refusesCouponThatTakesNothingOff() {
    // 0%, $0 off and a $0 maximum discount are refused at save (KAN-264).
    assertInvalid()
        .isThrownBy(() -> terms(CouponType.PERCENTAGE, BigDecimal.ZERO, null, null, null));
    assertInvalid()
        .isThrownBy(() -> terms(CouponType.FIXED_AMOUNT, null, new BigDecimal("0.00"), null, null));
    assertInvalid()
        .isThrownBy(
            () -> terms(CouponType.SPEND_X_GET_Y, null, BigDecimal.ZERO, BigDecimal.TEN, null));
    assertInvalid()
        .isThrownBy(() ->
            new CouponTerms(
                CouponType.PERCENTAGE,
                BigDecimal.TEN,
                null,
                null,
                null,
                BigDecimal.ZERO,
                null,
                FROM,
                null,
                null,
                null,
                false));
  }

  @Test
  void create_refusesNegativeAmounts() {
    assertInvalid()
        .isThrownBy(
            () -> terms(CouponType.FIXED_AMOUNT, null, new BigDecimal("-0.01"), null, null));
  }

  @Test
  void create_refusesAnEndBeforeTheStart() {
    assertInvalid()
        .isThrownBy(() ->
            new CouponTerms(
                CouponType.FIXED_AMOUNT,
                null,
                TWO,
                null,
                null,
                null,
                null,
                FROM,
                FROM,
                null,
                null,
                false));
  }

  @Test
  void create_refusesUseLimitsBelowOne() {
    assertInvalid().isThrownBy(() -> limits(0, null));
    assertInvalid().isThrownBy(() -> limits(null, 0));
    assertThat(limits(5, 1).maxUsesPerCustomer()).isOne();
  }

  @Test
  void needsCustomer_isTrueForPerCustomerLimitsAndFirstOrders() {
    assertThat(limits(5, null).needsCustomer()).isFalse();
    assertThat(limits(null, 2).needsCustomer()).isTrue();
    assertThat(
            new CouponTerms(
                    CouponType.FIXED_AMOUNT,
                    null,
                    TWO,
                    null,
                    null,
                    null,
                    null,
                    FROM,
                    null,
                    null,
                    null,
                    true)
                .needsCustomer())
        .isTrue();
  }

  @Test
  void create_refusesWithTheTermsCode() {
    assertInvalid()
        .isThrownBy(() -> terms(CouponType.PERCENTAGE, null, null, null, null))
        .satisfies(
            error -> assertThat(error.code()).isEqualTo(CouponErrorCode.COUPON_TERMS_INVALID));
  }

  private static ThrowableTypeAssert<DomainException> assertInvalid() {
    return assertThatExceptionOfType(DomainException.class);
  }

  private static CouponTerms limits(Integer maxUses, Integer perCustomer) {
    return new CouponTerms(
        CouponType.FIXED_AMOUNT,
        null,
        TWO,
        null,
        null,
        null,
        null,
        FROM,
        null,
        maxUses,
        perCustomer,
        false);
  }

  private static CouponTerms terms(
      CouponType type, BigDecimal percent, BigDecimal amount, BigDecimal spend, UUID freeItem) {
    return new CouponTerms(
        type, percent, amount, spend, freeItem, null, null, FROM, null, null, null, false);
  }
}
