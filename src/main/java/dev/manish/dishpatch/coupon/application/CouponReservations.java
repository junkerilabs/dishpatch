package dev.manish.dishpatch.coupon.application;

import dev.manish.dishpatch.coupon.CouponErrorCode;
import dev.manish.dishpatch.coupon.CouponUsage;
import dev.manish.dishpatch.coupon.domain.CouponRedemption;
import dev.manish.dishpatch.coupon.infrastructure.CouponRedemptionRepository;
import dev.manish.dishpatch.coupon.infrastructure.CouponRepository;
import dev.manish.dishpatch.coupon.infrastructure.CouponUses;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Coupon uses for orders (KAN-103). Taking a use is one conditional update that locks the coupon's
 * row, so the coupon's total limit holds under concurrent checkouts, and a customer's own limit is
 * counted again behind that lock.
 */
@Service
public class CouponReservations implements CouponUsage {

  private final CouponRepository coupons;
  private final CouponRedemptionRepository redemptions;
  private final CouponUses uses;

  /**
   * Creates the service.
   *
   * @param coupons reads a coupon's per-customer limit
   * @param redemptions reads and saves coupon uses
   * @param uses moves the coupons' use counters
   */
  public CouponReservations(
      CouponRepository coupons, CouponRedemptionRepository redemptions, CouponUses uses) {
    this.coupons = coupons;
    this.redemptions = redemptions;
    this.uses = uses;
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void reserve(UUID couponId, UUID orderId, Optional<UUID> customerId, Money discount) {
    // Defence in depth behind CouponRules: a zero discount never spends a use (BR-024).
    if (discount.amount().signum() == 0) {
      throw refused(CouponErrorCode.COUPON_NO_DISCOUNT);
    }
    if (!uses.take(couponId)) {
      throw refused(CouponErrorCode.COUPON_NOT_VALID);
    }
    Integer perCustomer =
        coupons.findById(couponId).map(coupon -> coupon.terms().maxUsesPerCustomer()).orElse(null);
    if (perCustomer != null
        && customerId.isPresent()
        && uses.byCustomer(couponId, customerId.get()) >= perCustomer) {
      throw refused(
          perCustomer == 1
              ? CouponErrorCode.COUPON_ALREADY_USED
              : CouponErrorCode.COUPON_CUSTOMER_LIMIT);
    }
    redemptions.save(
        CouponRedemption.reserve(couponId, orderId, customerId.orElse(null), discount));
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void markUsed(UUID orderId) {
    redemptions.findByOrderId(orderId).ifPresent(CouponRedemption::markUsed);
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void release(UUID orderId) {
    Optional<CouponRedemption> redemption = redemptions.findByOrderId(orderId);
    if (redemption.isPresent() && redemption.get().release()) {
      uses.giveBack(redemption.get().getCouponId());
    }
  }

  private static DomainException refused(CouponErrorCode code) {
    return new DomainException(code, "%s.".formatted(code.title()));
  }
}
