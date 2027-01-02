package dev.manish.dishpatch.order;

import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Money a till took for an order or gave back on it (KAN-375).
 *
 * @param id the payment or the refund
 * @param kind whether the money came in or went back
 * @param type what it was paid with
 * @param tenderName what the location's own way to pay is called; empty for any other
 * @param amount how much of the order it paid or gave back
 * @param tip the tip in the amount; zero for none
 * @param given what the guest handed over, for a payment in cash
 * @param person the staff member who took it or gave it back
 * @param device the paired till
 * @param drawerSession the drawer session it belongs to; only cash has one
 * @param reference the card machine's slip number, the card's last four digits, the delivery
 *     service's order number or the number on a voucher; empty for none
 * @param cardApplication the application on the chip of a card held to a reader, for a receipt;
 *     empty for none
 * @param at when
 * @param paymentId for money that went back, the payment that it went back on
 * @param difference whether it went back because the order came to less, or because the guest paid
 *     that part another way, which the order's total says already; otherwise it was refunded
 * @param left of a payment, what could still go back on it
 * @param items the units per order line that the guest paid for; empty when they paid an amount
 * @param correctedFrom what staff had recorded by mistake before a manager put the payment right
 * @param giftCardLeft what the payment left on the gift card that made it; empty for any other way
 */
public record OrderTender(
    UUID id,
    Kind kind,
    Type type,
    Optional<String> tenderName,
    Money amount,
    Money tip,
    Optional<Money> given,
    UUID person,
    UUID device,
    Optional<UUID> drawerSession,
    Optional<String> reference,
    Optional<String> cardApplication,
    Instant at,
    Optional<UUID> paymentId,
    boolean difference,
    Money left,
    Map<UUID, Integer> items,
    Optional<Type> correctedFrom,
    Optional<Money> giftCardLeft) {

  /** Checks the parts are present. */
  public OrderTender {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(tenderName, "tenderName");
    Objects.requireNonNull(tip, "tip");
    Objects.requireNonNull(paymentId, "paymentId");
    Objects.requireNonNull(left, "left");
    items = Map.copyOf(items);
    Objects.requireNonNull(correctedFrom, "correctedFrom");
    Objects.requireNonNull(giftCardLeft, "giftCardLeft");
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(amount, "amount");
    Objects.requireNonNull(given, "given");
    Objects.requireNonNull(person, "person");
    Objects.requireNonNull(device, "device");
    Objects.requireNonNull(drawerSession, "drawerSession");
    Objects.requireNonNull(reference, "reference");
    Objects.requireNonNull(cardApplication, "cardApplication");
    Objects.requireNonNull(at, "at");
  }

  /**
   * What went back to the guest out of what they handed over.
   *
   * @return the change, or empty when nothing says what was given
   */
  public Optional<Money> change() {
    return given.map(money -> money.minus(amount));
  }

  /** Whether money came in or went back. */
  public enum Kind {
    /** The guest paid. */
    PAYMENT,
    /** The guest got money back. */
    REFUND
  }

  /** What the money was. */
  public enum Type {
    /** Notes and coins. */
    CASH,
    /** A card, on the restaurant's own card machine. */
    CARD,
    /** Nothing here: Grubhub collected it from the guest (KAN-460). */
    GRUBHUB,
    /** Nothing here: DoorDash collected it from the guest. */
    DOORDASH,
    /** Nothing here: Uber Eats collected it from the guest. */
    UBER_EATS,
    /** Nothing here: a way to pay that the location's managers added (KAN-461). */
    CUSTOM_TENDER,
    /** The restaurant's own gift card, which was paid for when it was sold (KAN-500). */
    GIFT_CARD,
    /** A card held to a reader at the till, charged through the location's Stripe account. */
    CARD_READER
  }
}
