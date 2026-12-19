package dev.manish.dishpatch.coupon.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CouponTest {

  private static final CouponTerms TERMS =
      new CouponTerms(
          CouponType.PERCENTAGE,
          BigDecimal.TEN,
          null,
          null,
          null,
          new BigDecimal("5.00"),
          new BigDecimal("15.00"),
          Instant.parse("2027-01-01T00:00:00Z"),
          Instant.parse("2027-02-01T00:00:00Z"),
          100,
          2,
          true);

  @Test
  void create_keepsTheCodeTermsAndLimits() {
    CouponScopes scopes =
        new CouponScopes(
            Set.of(UUID.randomUUID()),
            Set.of(UUID.randomUUID()),
            Set.of(UUID.randomUUID()),
            Set.of(UUID.randomUUID()));

    Coupon coupon = Coupon.create("  Spring10 ", "  For the spring menu ", TERMS, scopes);

    assertThat(coupon.getCode()).isEqualTo("Spring10");
    assertThat(coupon.getDescription()).contains("For the spring menu");
    assertThat(coupon.getStatus()).isEqualTo(CouponStatus.ACTIVE);
    assertThat(coupon.getUsesCount()).isZero();
    assertThat(coupon.terms()).isEqualTo(TERMS);
    assertThat(coupon.scopes()).isEqualTo(scopes);
  }

  @Test
  void create_treatsBlankDescriptionsAsNone() {
    assertThat(Coupon.create("A", " ", TERMS, CouponScopes.OPEN).getDescription()).isEmpty();
    assertThat(Coupon.create("A", null, TERMS, CouponScopes.OPEN).getDescription()).isEmpty();
  }

  @Test
  void create_refusesCodesThatDoNotFit() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> Coupon.create("  ", null, TERMS, CouponScopes.OPEN));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> Coupon.create("TWO WORDS", null, TERMS, CouponScopes.OPEN));
    assertThatIllegalArgumentException()
        .isThrownBy(() -> Coupon.create("X".repeat(51), null, TERMS, CouponScopes.OPEN));
    assertThat(Coupon.create("X".repeat(50), null, TERMS, CouponScopes.OPEN).getCode()).hasSize(50);
  }

  @Test
  void create_refusesLongDescriptions() {
    assertThatIllegalArgumentException()
        .isThrownBy(() -> Coupon.create("A", "d".repeat(501), TERMS, CouponScopes.OPEN));
  }
}
