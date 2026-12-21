package dev.manish.dishpatch.coupon.application;

import dev.manish.dishpatch.coupon.domain.CouponScopes;
import dev.manish.dishpatch.coupon.domain.CouponTerms;
import java.util.Objects;

/**
 * A coupon as an owner writes it, to create or to replace one.
 *
 * @param code the code, without spaces, up to 50 characters
 * @param description a note for staff; blank for none
 * @param terms what it gives and when
 * @param scopes who and what it is limited to
 */
public record CouponDraft(String code, String description, CouponTerms terms, CouponScopes scopes) {

  /** Checks the required parts. */
  public CouponDraft {
    Objects.requireNonNull(code, "code");
    Objects.requireNonNull(terms, "terms");
    Objects.requireNonNull(scopes, "scopes");
  }
}
