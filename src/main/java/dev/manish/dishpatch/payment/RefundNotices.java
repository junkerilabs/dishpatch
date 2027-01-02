package dev.manish.dishpatch.payment;

import dev.manish.dishpatch.shared.Money;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** What a guest is told about money that went back to them. */
public interface RefundNotices {

  /**
   * A refund that went through. For one to a card this asks Stripe which card it was, so call it
   * outside a transaction.
   *
   * @param refundId a refund of the current tenant
   * @return what to tell, or empty when it did not go through or a delivery service, which the
   *     guest paid, gives the money back
   */
  Optional<RefundNotice> find(UUID refundId);

  /**
   * The newest refund of an order that went through.
   *
   * @param orderId the order
   * @return the refund, or empty when the order has none
   */
  Optional<UUID> latest(UUID orderId);

  /** Where the money went. */
  enum Way {
    /** To a card through Stripe, which takes days to show it. */
    CARD,
    /** To a card on the restaurant's own machine. */
    CARD_MACHINE,
    /** Handed over at the counter. */
    CASH,
    /** Onto the gift card. */
    GIFT_CARD,
    /** The way the guest paid, which the restaurant named itself. */
    OTHER
  }

  /**
   * A refund that went through.
   *
   * @param orderId the order
   * @param amount what went back
   * @param paidBackInFull whether the guest now has everything back
   * @param units the units it gives back of each order line; empty when it is not about dishes
   * @param way where the money went
   * @param card the card's brand and last four digits, such as {@code Visa ending in 4242}, when
   *     known
   */
  record RefundNotice(
      UUID orderId,
      Money amount,
      boolean paidBackInFull,
      Map<UUID, Integer> units,
      Way way,
      Optional<String> card) {

    /** Checks the parts are present and copies the units. */
    public RefundNotice {
      Objects.requireNonNull(orderId, "orderId");
      Objects.requireNonNull(amount, "amount");
      units = Map.copyOf(units);
      Objects.requireNonNull(way, "way");
      Objects.requireNonNull(card, "card");
    }
  }
}
