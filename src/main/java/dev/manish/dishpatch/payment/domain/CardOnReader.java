package dev.manish.dishpatch.payment.domain;

import java.util.Objects;
import java.util.Optional;

/**
 * The card that a guest held to a reader (KAN-374), as a receipt names it.
 *
 * @param card its brand and last four digits, such as {@code Visa 4242}
 * @param application the chip's application and its id, which the card networks want on a receipt,
 *     such as {@code Visa Credit, AID A0000000031010}; empty for a card that was swiped
 */
public record CardOnReader(String card, Optional<String> application) {

  /** Checks the parts are present. */
  public CardOnReader {
    Objects.requireNonNull(card, "card");
    Objects.requireNonNull(application, "application");
  }
}
