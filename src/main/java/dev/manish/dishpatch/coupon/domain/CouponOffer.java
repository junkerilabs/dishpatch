package dev.manish.dishpatch.coupon.domain;

import java.util.Set;

/**
 * What a coupon gave when an order got it. A later change of the coupon is not for that order.
 *
 * @param terms how much it takes off, and from how much on
 * @param scopes the dishes it is for; whom and where it is for was checked already
 */
public record CouponOffer(CouponTerms terms, CouponScopes scopes) {

  /**
   * What a coupon gives now.
   *
   * @param coupon the coupon
   * @return its terms and dishes, without the customers it names
   */
  public static CouponOffer of(Coupon coupon) {
    CouponScopes all = coupon.scopes();
    return new CouponOffer(
        coupon.terms(), new CouponScopes(Set.of(), Set.of(), all.items(), all.categories()));
  }
}
