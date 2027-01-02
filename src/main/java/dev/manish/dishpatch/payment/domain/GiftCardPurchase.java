package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A gift card that a guest buys on the website (KAN-500), from before the payment. The card itself
 * is made once the payment arrived.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "gift_card_purchases")
public class GiftCardPurchase extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false, updatable = false)
  private BigDecimal amount;

  @Column(nullable = false, updatable = false)
  private String currency;

  @Column(nullable = false, updatable = false)
  private String buyerName;

  @Column(nullable = false, updatable = false)
  private String buyerEmail;

  @Column(updatable = false)
  private String recipient;

  @Column(updatable = false)
  private String recipientEmail;

  @Column(updatable = false)
  private String message;

  // The website's own key for the purchase, so that one sent again finds the first.
  @Column(updatable = false)
  private String requestKey;

  private String externalId;

  private UUID giftCardId;

  private Instant paidAt;

  @Column(nullable = false)
  private BigDecimal refunded;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate. */
  protected GiftCardPurchase() {}

  /**
   * Starts a purchase.
   *
   * @param locationId the location whose payment account collects the money
   * @param amount what goes on the card
   * @param buyer who pays
   * @param gift whom it is for, or {@code null} for the buyer
   */
  public GiftCardPurchase(UUID locationId, Money amount, Buyer buyer, @Nullable Gift gift) {
    if (amount.amount().signum() <= 0) {
      throw new IllegalArgumentException("A gift card is sold for more than nothing");
    }
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.amount = amount.amount();
    this.currency = amount.currency().getCurrencyCode();
    this.buyerName = buyer.name().strip();
    this.buyerEmail = buyer.email().strip();
    if (gift != null) {
      this.recipient = gift.name().strip();
      this.recipientEmail = gift.email().strip();
      this.message =
          gift.message() == null || gift.message().isBlank() ? null : gift.message().strip();
    }
    this.refunded = BigDecimal.ZERO.setScale(amount.amount().scale());
  }

  /**
   * Keeps the website's own key for the purchase. Call it before saving.
   *
   * @param key the key
   * @return this purchase
   */
  public GiftCardPurchase asked(String key) {
    requestKey = Objects.requireNonNull(key, "key");
    return this;
  }

  /**
   * Whether another request asks for just this purchase.
   *
   * @param other what it asks for, not yet saved
   * @return true when the location, the amount, the buyer and the recipient are the same
   */
  public boolean isSameAs(GiftCardPurchase other) {
    return locationId.equals(other.locationId)
        && getAmount().equals(other.getAmount())
        && getBuyer().equals(other.getBuyer())
        && getGift().equals(other.getGift());
  }

  /**
   * Notes the provider's payment, which one purchase has once.
   *
   * @param id the provider's id
   * @return whether this is the purchase's payment
   */
  public boolean isPaidWith(String id) {
    if (externalId == null) {
      externalId = Objects.requireNonNull(id, "id");
    }
    return externalId.equals(id);
  }

  /**
   * The payment arrived and made the card.
   *
   * @param card the card
   * @param at when
   */
  public void paid(GiftCard card, Instant at) {
    if (paidAt != null || externalId == null) {
      throw new IllegalStateException("A purchase makes one card, once it has a payment");
    }
    giftCardId = Objects.requireNonNull(card.getId(), "card id");
    paidAt = Objects.requireNonNull(at, "at");
  }

  /**
   * Gives some of the price back to the buyer.
   *
   * @param back how much, more than nothing
   */
  public void refund(Money back) {
    if (back.amount().signum() <= 0 || back.isGreaterThan(getRefundable())) {
      throw new IllegalStateException("Some goes back, and no more than was paid");
    }
    refunded = refunded.add(back.amount());
  }

  /**
   * The location whose payment account collects the money.
   *
   * @return its id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * What goes on the card, which is what it costs.
   *
   * @return the amount
   */
  public Money getAmount() {
    return new Money(amount, Currency.getInstance(currency));
  }

  /**
   * What could still go back to the buyer's card.
   *
   * @return the price less what went back
   */
  public Money getRefundable() {
    return new Money(amount.subtract(refunded), Currency.getInstance(currency));
  }

  /**
   * Who pays.
   *
   * @return the buyer
   */
  public Buyer getBuyer() {
    return new Buyer(buyerName, buyerEmail);
  }

  /**
   * Whom the card is for.
   *
   * @return the gift, or empty for the buyer
   */
  public Optional<Gift> getGift() {
    return Optional.ofNullable(recipientEmail).map(email -> new Gift(recipient, email, message));
  }

  /**
   * The provider's payment.
   *
   * @return its id, or empty before there is one
   */
  public Optional<String> getExternalId() {
    return Optional.ofNullable(externalId);
  }

  /**
   * The card that it made.
   *
   * @return its id, or empty before the payment arrived
   */
  public Optional<UUID> getGiftCardId() {
    return Optional.ofNullable(giftCardId);
  }

  /**
   * When the payment arrived.
   *
   * @return the moment, or empty
   */
  public Optional<Instant> getPaidAt() {
    return Optional.ofNullable(paidAt);
  }

  /**
   * Who pays for a card.
   *
   * @param name their name
   * @param email where the receipt goes
   */
  public record Buyer(String name, String email) {}

  /**
   * Whom a card is for.
   *
   * @param name their name
   * @param email where the code goes
   * @param message what the buyer wrote to them, or {@code null}
   */
  public record Gift(String name, String email, @Nullable String message) {}
}
