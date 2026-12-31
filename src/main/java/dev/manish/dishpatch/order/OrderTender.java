package dev.manish.dishpatch.order;

import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Money a till took for an order or gave back on it (KAN-375).
 *
 * @param kind whether the money came in or went back
 * @param type what it was paid with
 * @param amount how much of the order it paid or gave back
 * @param given what the guest handed over, for a payment in cash
 * @param person the staff member who took it or gave it back
 * @param device the paired till
 * @param drawerSession the drawer session it belongs to; only cash has one
 * @param reference the card machine's slip number, the card's last four digits, the delivery
 *     service's order number or the number on a voucher; empty for none
 * @param at when
 */
public record OrderTender(
    Kind kind,
    Type type,
    Money amount,
    Optional<Money> given,
    UUID person,
    UUID device,
    Optional<UUID> drawerSession,
    Optional<String> reference,
    Instant at) {

  /** Checks the parts are present. */
  public OrderTender {
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(amount, "amount");
    Objects.requireNonNull(given, "given");
    Objects.requireNonNull(person, "person");
    Objects.requireNonNull(device, "device");
    Objects.requireNonNull(drawerSession, "drawerSession");
    Objects.requireNonNull(reference, "reference");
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
    CUSTOM_TENDER
  }
}
