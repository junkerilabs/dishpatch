package dev.manish.dishpatch.coupon.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.coupon.CouponErrorCode;
import dev.manish.dishpatch.coupon.domain.CouponScopes;
import dev.manish.dishpatch.coupon.domain.CouponTerms;
import dev.manish.dishpatch.coupon.domain.CouponType;
import dev.manish.dishpatch.coupon.infrastructure.CouponRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;

/** How saving a coupon reads the database's refusals. */
class CouponAdminTest {

  private static final CouponDraft DRAFT =
      new CouponDraft(
          "SAVE10",
          null,
          new CouponTerms(
              CouponType.PERCENTAGE,
              BigDecimal.TEN,
              null,
              null,
              null,
              null,
              null,
              Instant.parse("2027-01-01T00:00:00Z"),
              null,
              null,
              null,
              false),
          CouponScopes.OPEN);

  private final CouponRepository coupons = mock(CouponRepository.class);
  private final CouponAdmin admin =
      new CouponAdmin(coupons, mock(ApplicationEventPublisher.class), Clock.systemUTC());

  @Test
  void create_readsTheCodeIndexAsCodeTaken() {
    refuseWith("uq_coupons_tenant_id_lower_code");

    assertRefused(CouponErrorCode.COUPON_CODE_TAKEN);
  }

  @Test
  void create_readsMissingReferencesAsTargetNotFound() {
    refuseWith("fk_coupon_scopes_tenant_id_item_id");

    assertRefused(CouponErrorCode.COUPON_TARGET_NOT_FOUND);
  }

  @Test
  void create_passesOnAnyOtherRefusal() {
    refuseWith("ck_coupons_code");

    assertThatThrownBy(() -> admin.create(DRAFT))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void create_passesOnRefusalsWithNoConstraint() {
    when(coupons.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("no cause"));

    assertThatThrownBy(() -> admin.create(DRAFT))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  private void refuseWith(String constraint) {
    when(coupons.saveAndFlush(any()))
        .thenThrow(
            new DataIntegrityViolationException(
                "refused",
                new ConstraintViolationException("refused", new SQLException(), constraint)));
  }

  private void assertRefused(CouponErrorCode code) {
    assertThatThrownBy(() -> admin.create(DRAFT))
        .isInstanceOfSatisfying(
            DomainException.class, error -> assertThat(error.code()).isEqualTo(code));
  }
}
