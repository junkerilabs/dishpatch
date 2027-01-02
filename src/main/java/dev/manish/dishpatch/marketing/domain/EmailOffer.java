package dev.manish.dishpatch.marketing.domain;

import dev.manish.dishpatch.shared.error.DomainException;
import java.math.BigDecimal;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What an automatic email gives.
 *
 * @param type how
 * @param percentOff the share off, for {@link Type#PERCENT_OFF}
 * @param amountOff the amount off, for {@link Type#AMOUNT_OFF}
 * @param freeItemId the dish, for {@link Type#FREE_DISH}; {@code null} until the owner picks one
 */
public record EmailOffer(
    Type type,
    @Nullable BigDecimal percentOff,
    @Nullable BigDecimal amountOff,
    @Nullable UUID freeItemId) {

  /** An email without an offer. */
  public static final EmailOffer NONE = new EmailOffer(Type.NONE, null, null, null);

  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

  /**
   * Checks that the parts belong to the type.
   *
   * @throws DomainException with {@link MarketingErrorCode#AUTOMATIC_EMAIL_INVALID}
   */
  public EmailOffer {
    boolean fits =
        switch (type) {
          case NONE -> percentOff == null && amountOff == null && freeItemId == null;
          case PERCENT_OFF ->
              percentOff != null
                  && percentOff.signum() > 0
                  && percentOff.compareTo(HUNDRED) <= 0
                  && amountOff == null
                  && freeItemId == null;
          case AMOUNT_OFF ->
              amountOff != null
                  && amountOff.signum() > 0
                  && percentOff == null
                  && freeItemId == null;
          case FREE_DISH -> percentOff == null && amountOff == null;
        };
    if (!fits) {
      throw new DomainException(
          MarketingErrorCode.AUTOMATIC_EMAIL_INVALID,
          "The amounts don't fit a %s offer.".formatted(type));
    }
  }

  static EmailOffer percentOff(String percent) {
    return new EmailOffer(Type.PERCENT_OFF, new BigDecimal(percent), null, null);
  }

  static EmailOffer freeDish(@Nullable UUID itemId) {
    return new EmailOffer(Type.FREE_DISH, null, null, itemId);
  }

  /**
   * Whether a guest gets something.
   *
   * @return false without an offer, and while the free dish isn't picked
   */
  public boolean isComplete() {
    return type != Type.NONE && (type != Type.FREE_DISH || freeItemId != null);
  }

  /** How an email's offer takes money off. */
  public enum Type {
    /** Only words. */
    NONE,
    /** A share of the order. */
    PERCENT_OFF,
    /** An amount. */
    AMOUNT_OFF,
    /** One of a dish. */
    FREE_DISH
  }
}
