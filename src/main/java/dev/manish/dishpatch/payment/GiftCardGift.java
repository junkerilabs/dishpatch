package dev.manish.dishpatch.payment;

import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * A gift card that a guest bought on the website, as its emails say it (KAN-500).
 *
 * @param locationId the location that sold it
 * @param code the card's code, in groups of four; it is money to whoever reads it
 * @param amount what was paid for it
 * @param paidAt when the payment arrived
 * @param buyerName who bought it
 * @param buyerEmail where the receipt goes
 * @param gift whom it is for; empty for the buyer
 */
public record GiftCardGift(
    UUID locationId,
    String code,
    Money amount,
    Instant paidAt,
    String buyerName,
    String buyerEmail,
    Optional<Recipient> gift) {

  /** Leaves the code and the people out, so that no log holds them. */
  @Override
  public String toString() {
    return "GiftCardGift[amount=" + amount + "]";
  }

  /**
   * Whom a gift card is for.
   *
   * @param name their name
   * @param email where the code goes
   * @param message what the buyer wrote to them
   */
  public record Recipient(String name, String email, Optional<String> message) {}
}
