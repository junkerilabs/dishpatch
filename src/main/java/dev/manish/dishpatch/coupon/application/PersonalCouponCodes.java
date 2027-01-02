package dev.manish.dishpatch.coupon.application;

import dev.manish.dishpatch.coupon.PersonalCoupons;
import dev.manish.dishpatch.coupon.domain.Coupon;
import dev.manish.dishpatch.coupon.domain.CouponTerms;
import dev.manish.dishpatch.coupon.domain.CouponType;
import dev.manish.dishpatch.coupon.infrastructure.CouponRepository;
import dev.manish.dishpatch.coupon.infrastructure.GuestCoupons;
import dev.manish.dishpatch.shared.privacy.CustomerIdentity;
import dev.manish.dishpatch.shared.privacy.CustomerRecords;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Codes for one guest (KAN-515). Each is a coupon of its own with one use, so checkout, the till,
 * cancelled orders and reports treat it as any other.
 */
@Service
class PersonalCouponCodes implements PersonalCoupons, CustomerRecords {

  /** Letters and digits that cannot be mistaken for each other when copied by hand. */
  private static final String SYMBOLS = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";

  /** Forty bits: guessing one that exists is hopeless, and it only works for its guest. */
  private static final int LENGTH = 8;

  private static final SecureRandom RANDOM = new SecureRandom();

  private final CouponRepository coupons;
  private final GuestCoupons guestCoupons;

  /**
   * Creates the service.
   *
   * @param coupons saves the coupons
   * @param guestCoupons reads and forgets a guest's codes
   */
  PersonalCouponCodes(CouponRepository coupons, GuestCoupons guestCoupons) {
    this.coupons = coupons;
    this.guestCoupons = guestCoupons;
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public PersonalCode give(PersonalOffer offer) {
    Coupon coupon =
        coupons.saveAndFlush(
            Coupon.forGuest(newCode(), offer.reason(), terms(offer), offer.guestEmail()));
    return new PersonalCode(coupon.getId(), coupon.getCode());
  }

  @Override
  public Map<String, List<?>> export(CustomerIdentity customer) {
    return Map.of("personalCodes", guestCoupons.of(customer.email()));
  }

  @Override
  public void erase(CustomerIdentity customer) {
    guestCoupons.forget(customer.email(), customer.erasedEmail());
  }

  private static CouponTerms terms(PersonalOffer offer) {
    BigDecimal percent = null;
    BigDecimal amount = null;
    UUID item = null;
    CouponType type =
        switch (offer.gift()) {
          case Gift.PercentOff off -> {
            percent = off.percent();
            yield CouponType.PERCENTAGE;
          }
          case Gift.AmountOff off -> {
            amount = off.amount();
            yield CouponType.FIXED_AMOUNT;
          }
          case Gift.FreeDish dish -> {
            item = dish.itemId();
            yield CouponType.FREE_ITEM;
          }
        };
    return new CouponTerms(
        type,
        percent,
        amount,
        null,
        item,
        null,
        offer.minimumOrder().orElse(null),
        offer.from(),
        offer.until(),
        1,
        null,
        false);
  }

  private static String newCode() {
    return RANDOM
        .ints(LENGTH, 0, SYMBOLS.length())
        .mapToObj(at -> String.valueOf(SYMBOLS.charAt(at)))
        .collect(Collectors.joining());
  }
}
