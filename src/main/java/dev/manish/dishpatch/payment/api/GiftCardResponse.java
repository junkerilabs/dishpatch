package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.domain.GiftCard;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * A gift card, without its code.
 *
 * @param id the card
 * @param lastFour the end of its code
 * @param balance what is left on it
 * @param currency the balance's currency
 * @param recipient whom it is for; absent when staff typed nobody
 * @param blocked whether it was stopped because the guest lost it
 * @param replacedBy the card that took its place; absent for none
 * @param locationId where it was sold
 * @param soldAt when
 */
public record GiftCardResponse(
    UUID id,
    @Schema(example = "C6WN", description = "The last four letters and digits of its code")
        String lastFour,
    BigDecimal balance,
    String currency,
    String recipient,
    boolean blocked,
    @Schema(description = "The card that took its place after it was lost") UUID replacedBy,
    UUID locationId,
    Instant soldAt) {

  static GiftCardResponse of(GiftCard card) {
    return new GiftCardResponse(
        card.getId(),
        card.getLastFour(),
        card.getBalance().amount(),
        card.getBalance().currency().getCurrencyCode(),
        card.getRecipient().orElse(null),
        card.getBlockedAt().isPresent(),
        card.getReplacedBy().orElse(null),
        card.getLocationId(),
        card.getCreatedAt());
  }
}
