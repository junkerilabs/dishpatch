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
 * A gift card that the restaurant sold (KAN-500). It pays for orders at any of its locations until
 * nothing is left, never expires and costs no fee. Every change of the balance has a {@link
 * GiftCardEntry}; whoever makes one locks the card first.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "gift_cards")
public class GiftCard extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false, updatable = false)
  private String codeHash;

  @Column(nullable = false)
  private String codeEncrypted;

  @Column(nullable = false, updatable = false)
  private String lastFour;

  @Column(nullable = false, updatable = false)
  private String currency;

  @Column(nullable = false)
  private BigDecimal balance;

  @Column(updatable = false)
  private String recipient;

  private Instant blockedAt;

  private UUID replacedBy;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate. */
  protected GiftCard() {}

  /**
   * A new card with nothing on it yet.
   *
   * @param locationId where it is sold
   * @param code what it is found by, already hashed and encrypted
   * @param currency what it holds
   * @param recipient whom it is for, or {@code null}
   */
  public GiftCard(UUID locationId, StoredCode code, Currency currency, @Nullable String recipient) {
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.codeHash = code.hash();
    this.codeEncrypted = code.encrypted();
    this.lastFour = code.lastFour();
    this.currency = currency.getCurrencyCode();
    this.balance = BigDecimal.ZERO.setScale(currency.getDefaultFractionDigits());
    this.recipient = recipient == null || recipient.isBlank() ? null : recipient.strip();
  }

  /**
   * Puts an amount on it.
   *
   * @param amount more than nothing
   */
  public void add(Money amount) {
    requireSome(amount);
    balance = balance.add(amount.amount());
  }

  /**
   * Takes an amount off it.
   *
   * @param amount more than nothing, and no more than is left
   * @throws IllegalStateException if less is left
   */
  public void take(Money amount) {
    requireSome(amount);
    if (amount.isGreaterThan(getBalance())) {
      throw new IllegalStateException("A gift card pays no more than is left on it");
    }
    balance = balance.subtract(amount.amount());
  }

  /**
   * Stops it, because the guest lost it. What is left stays on it.
   *
   * @param at when
   * @return false when it was stopped before
   */
  public boolean block(Instant at) {
    if (blockedAt != null) {
      return false;
    }
    blockedAt = Objects.requireNonNull(at, "at");
    return true;
  }

  /**
   * Lets it pay again.
   *
   * @return false when nobody had stopped it
   * @throws IllegalStateException if another card took its place
   */
  public boolean unblock() {
    if (replacedBy != null) {
      throw new IllegalStateException("Another card took this one's place");
    }
    boolean wasBlocked = blockedAt != null;
    blockedAt = null;
    return wasBlocked;
  }

  /**
   * Notes the card that took its place, which has what was left.
   *
   * @param other the new card
   * @throws IllegalStateException if it is not blocked or has something left
   */
  public void replacedBy(GiftCard other) {
    if (blockedAt == null || balance.signum() != 0) {
      throw new IllegalStateException("Only a blocked card with nothing left is replaced");
    }
    replacedBy = Objects.requireNonNull(other.getId(), "card id");
  }

  private void requireSome(Money amount) {
    if (!amount.currency().getCurrencyCode().equals(currency) || amount.amount().signum() <= 0) {
      throw new IllegalArgumentException("A gift card moves more than nothing of its currency");
    }
  }

  /**
   * Where it was sold.
   *
   * @return the location
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * What the card is found by.
   *
   * @return the code's hash
   */
  public String getCodeHash() {
    return codeHash;
  }

  /**
   * The code, encrypted.
   *
   * @return the ciphertext
   */
  public String getCodeEncrypted() {
    return codeEncrypted;
  }

  /**
   * The code's last four characters, which are safe to show.
   *
   * @return such as {@code 7KQ2}
   */
  public String getLastFour() {
    return lastFour;
  }

  /**
   * What is left on it.
   *
   * @return the balance
   */
  public Money getBalance() {
    return new Money(balance, Currency.getInstance(currency));
  }

  /**
   * Whom it is for.
   *
   * @return the name staff typed, or empty
   */
  public Optional<String> getRecipient() {
    return Optional.ofNullable(recipient);
  }

  /**
   * When it was stopped.
   *
   * @return the time, or empty while it pays
   */
  public Optional<Instant> getBlockedAt() {
    return Optional.ofNullable(blockedAt);
  }

  /**
   * The card that took its place.
   *
   * @return its id, or empty
   */
  public Optional<UUID> getReplacedBy() {
    return Optional.ofNullable(replacedBy);
  }

  /**
   * A card's code as it is stored.
   *
   * @param hash what it is found by
   * @param encrypted the code, to print it again
   * @param lastFour its last four characters
   */
  public record StoredCode(String hash, String encrypted, String lastFour) {}
}
