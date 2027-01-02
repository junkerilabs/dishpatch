package dev.manish.dishpatch.coupon.application;

import dev.manish.dishpatch.coupon.CouponErrorCode;
import dev.manish.dishpatch.coupon.CouponLine;
import dev.manish.dishpatch.coupon.CouponQuote;
import dev.manish.dishpatch.coupon.CouponUsage;
import dev.manish.dishpatch.coupon.domain.CouponOffer;
import dev.manish.dishpatch.coupon.domain.CouponRedemption;
import dev.manish.dishpatch.coupon.domain.CouponRules;
import dev.manish.dishpatch.coupon.domain.CouponTerms;
import dev.manish.dishpatch.coupon.domain.RedemptionStatus;
import dev.manish.dishpatch.coupon.infrastructure.CouponRedemptionRepository;
import dev.manish.dishpatch.coupon.infrastructure.CouponRepository;
import dev.manish.dishpatch.coupon.infrastructure.CouponUses;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Coupon uses for orders (KAN-103). Taking a use is one conditional update that locks the coupon's
 * row, so the coupon's total limit holds under concurrent checkouts, and a customer's own limit is
 * counted again behind that lock. The same update refuses a coupon that was edited or archived
 * since it was checked, so an order never gets a discount the coupon no longer gives (KAN-280).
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
  public void reserve(CouponQuote quote, UUID orderId, Optional<UUID> customerId) {
    // Defence in depth behind CouponRules: a zero discount never spends a use (BR-024).
    if (quote.discount().amount().signum() == 0) {
      throw refused(CouponErrorCode.COUPON_NO_DISCOUNT);
    }
    UUID couponId = quote.couponId();
    if (!uses.take(couponId, quote.version())) {
      throw refused(CouponErrorCode.COUPON_NOT_VALID);
    }
    // The version still matches, so the terms read here are the ones the check accepted.
    CouponOffer offer = CouponOffer.of(coupons.findById(couponId).orElseThrow());
    CouponTerms terms = offer.terms();
    if (terms.needsCustomer() && customerId.isPresent()) {
      requireCustomerMayUse(terms, uses.byCustomer(couponId, customerId.get()));
      // Only one order is the first, whichever first-order coupons two checkouts at once use.
      if (terms.firstOrderOnly() && uses.hasFirstOrderCoupon(customerId.get(), orderId)) {
        throw refused(CouponErrorCode.COUPON_FIRST_ORDER_ONLY);
      }
    }
    redemptions.save(
        redemptions
            .findByOrderId(orderId)
            .map(earlier ->
                earlier.reserveAgain(couponId, customerId.orElse(null), quote.discount(), offer))
            .orElseGet(() ->
                CouponRedemption.reserve(
                    couponId, orderId, customerId.orElse(null), quote.discount(), offer)));
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<Money> reprice(UUID orderId, List<CouponLine> lines) {
    return redemptions
        .findByOrderId(orderId)
        .filter(redemption -> redemption.getStatus() != RedemptionStatus.RELEASED)
        .flatMap(redemption ->
            redemption
                .getOffer()
                .or(() -> coupons.findById(redemption.getCouponId()).map(CouponOffer::of))
                .filter(offer -> CouponRules.fits(offer.terms(), offer.scopes(), lines))
                .map(offer -> CouponRules.discount(offer.terms(), offer.scopes(), lines))
                .map(redemption::reprice));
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

  /** Checks again, behind the coupon's lock, what two checkouts at once could both pass before. */
  private static void requireCustomerMayUse(CouponTerms terms, int held) {
    Integer perCustomer = terms.maxUsesPerCustomer();
    if (perCustomer != null && held >= perCustomer) {
      throw refused(
          perCustomer == 1
              ? CouponErrorCode.COUPON_ALREADY_USED
              : CouponErrorCode.COUPON_CUSTOMER_LIMIT);
    }
    if (terms.firstOrderOnly() && held > 0) {
      throw refused(CouponErrorCode.COUPON_FIRST_ORDER_ONLY);
    }
  }

  private static DomainException refused(CouponErrorCode code) {
    return new DomainException(code, "%s.".formatted(code.title()));
  }
}
