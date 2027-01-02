package dev.manish.dishpatch.coupon;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Makes codes that one guest can use once (KAN-515), online and at the till. */
public interface PersonalCoupons {

  /**
   * Makes a code for a guest. Call it in the transaction that keeps the code for them.
   *
   * @param offer who it is for and what it gives
   * @return the new code
   */
  PersonalCode give(PersonalOffer offer);

  /**
   * What a code gives and to whom.
   *
   * @param guestEmail the guest's address, in any case
   * @param reason what it was given for, for the restaurant's reports
   * @param gift what it gives
   * @param minimumOrder the smallest order it works on, or empty for any
   * @param from when it starts
   * @param until when it ends
   */
  record PersonalOffer(
      String guestEmail,
      String reason,
      Gift gift,
      Optional<BigDecimal> minimumOrder,
      Instant from,
      Instant until) {

    /** Checks the parts are present. */
    public PersonalOffer {
      Objects.requireNonNull(guestEmail, "guestEmail");
      Objects.requireNonNull(reason, "reason");
      Objects.requireNonNull(gift, "gift");
      Objects.requireNonNull(minimumOrder, "minimumOrder");
      Objects.requireNonNull(from, "from");
      Objects.requireNonNull(until, "until");
    }

    /** Leaves out whose it is. */
    @Override
    public String toString() {
      return "PersonalOffer[reason=%s]".formatted(reason);
    }
  }

  /** What a code gives. */
  sealed interface Gift {

    /**
     * A share of the order.
     *
     * @param percent more than 0, at most 100
     */
    record PercentOff(BigDecimal percent) implements Gift {}

    /**
     * An amount.
     *
     * @param amount more than 0, in the order's currency
     */
    record AmountOff(BigDecimal amount) implements Gift {}

    /**
     * One of a dish, without its paid choices.
     *
     * @param itemId the dish
     */
    record FreeDish(UUID itemId) implements Gift {}
  }

  /**
   * A code that was made.
   *
   * @param couponId its coupon
   * @param code what the guest types
   */
  record PersonalCode(UUID couponId, String code) {}
}
