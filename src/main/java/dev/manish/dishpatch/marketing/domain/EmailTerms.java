package dev.manish.dishpatch.marketing.domain;

import java.math.BigDecimal;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * What an automatic email gives, and its days.
 *
 * @param offer what a guest gets
 * @param minimumOrder the smallest order the code works on, or {@code null} for any
 * @param validDays the days a code works: from the email on, or after the birthday
 * @param afterCount days without an order, days before the birthday or every how many orders
 */
public record EmailTerms(
    EmailOffer offer, @Nullable BigDecimal minimumOrder, int validDays, int afterCount) {

  /** Checks the offer is there. */
  public EmailTerms {
    Objects.requireNonNull(offer, "offer");
  }
}
