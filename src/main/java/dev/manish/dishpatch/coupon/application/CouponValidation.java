package dev.manish.dishpatch.coupon.application;

import dev.manish.dishpatch.coupon.CouponCheck;
import dev.manish.dishpatch.coupon.CouponChecks;
import dev.manish.dishpatch.coupon.CouponErrorCode;
import dev.manish.dishpatch.coupon.CouponQuote;
import dev.manish.dishpatch.coupon.domain.Coupon;
import dev.manish.dishpatch.coupon.domain.CouponRules;
import dev.manish.dishpatch.coupon.domain.CouponScopes;
import dev.manish.dishpatch.coupon.domain.CouponTerms;
import dev.manish.dishpatch.coupon.domain.CouponType;
import dev.manish.dishpatch.coupon.infrastructure.CouponRepository;
import dev.manish.dishpatch.coupon.infrastructure.CouponUses;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.Clock;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Checks a coupon code against an order with {@link CouponRules}, for quotes and orders alike. */
@Service
public class CouponValidation implements CouponChecks {

  private final CouponRepository coupons;
  private final CouponUses uses;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param coupons reads coupons
   * @param uses counts a customer's uses
   * @param clock the time a coupon is checked at
   */
  public CouponValidation(CouponRepository coupons, CouponUses uses, Clock clock) {
    this.coupons = coupons;
    this.uses = uses;
    this.clock = clock;
  }

  @Override
  @Transactional(readOnly = true)
  public CouponQuote check(CouponCheck check) {
    Coupon coupon =
        coupons
            .findByCode(check.code().strip())
            .orElseThrow(() -> refused(CouponErrorCode.COUPON_NOT_FOUND));
    CouponTerms terms = coupon.terms();
    CouponScopes scopes = coupon.scopes();
    requireGuest(coupon, check);
    int customerUses =
        check.customerId().map(customer -> uses.byCustomer(coupon.getId(), customer)).orElse(0);
    Optional<CouponErrorCode> refusal =
        CouponRules.refusal(
            coupon.isArchived(),
            terms,
            scopes,
            coupon.getUsesCount(),
            customerUses,
            check,
            clock.instant());
    if (refusal.isPresent()) {
      throw refusal.get() == CouponErrorCode.COUPON_NO_DISCOUNT
              && terms.type() == CouponType.FREE_ITEM
          ? new DomainException(
              CouponErrorCode.COUPON_NO_DISCOUNT,
              "Add the free dish to the order first. If it is sold out, the code keeps working"
                  + " until it ends.")
          : refused(refusal.get());
    }
    return new CouponQuote(
        coupon.getId(),
        coupon.getVersion(),
        coupon.getCode(),
        CouponRules.discount(terms, scopes, check.lines()),
        coupon.getGuestEmail());
  }

  /**
   * Keeps a code for one guest to them (KAN-515). An order without an address passes: a quote is
   * asked before the guest typed it, and at the till the code says who the guest is.
   */
  private static void requireGuest(Coupon coupon, CouponCheck check) {
    Optional<String> guest = coupon.getGuestEmail();
    if (guest.isEmpty()) {
      return;
    }
    if (check.email().filter(email -> !email.strip().equalsIgnoreCase(guest.get())).isPresent()) {
      throw new DomainException(
          CouponErrorCode.COUPON_NOT_FOR_GUEST,
          "This code is for another guest. It works with the email address it was sent to.");
    }
    if (coupon.getUsesCount() > 0) {
      throw new DomainException(
          CouponErrorCode.COUPON_ALREADY_USED, "This code works once, and it was used already.");
    }
  }

  private static DomainException refused(CouponErrorCode code) {
    return new DomainException(code, "%s.".formatted(code.title()));
  }
}
