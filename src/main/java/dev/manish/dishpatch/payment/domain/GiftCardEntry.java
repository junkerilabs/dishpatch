package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One change of a gift card's balance (KAN-500): a financial record that never changes.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "gift_card_entries")
public class GiftCardEntry extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID giftCardId;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private GiftCardEntryKind kind;

  @Column(nullable = false, updatable = false)
  private BigDecimal amount;

  @Column(nullable = false, updatable = false)
  private BigDecimal balanceAfter;

  @Enumerated(EnumType.STRING)
  @Column(updatable = false)
  private PaymentProvider way;

  @Column(updatable = false)
  private String reference;

  @Column(updatable = false)
  private UUID orderId;

  @Column(updatable = false)
  private UUID paymentId;

  @Column(updatable = false)
  private UUID refundId;

  @Column(updatable = false)
  private UUID otherCardId;

  @Column(updatable = false)
  private UUID person;

  @Column(updatable = false)
  private UUID deviceId;

  @Column(updatable = false)
  private UUID drawerSessionId;

  /** For Hibernate. */
  protected GiftCardEntry() {}

  private GiftCardEntry(GiftCard card, GiftCardEntryKind kind, Money amount, Where where) {
    this.giftCardId = Objects.requireNonNull(card.getId(), "card id");
    this.locationId = Objects.requireNonNull(where.locationId(), "locationId");
    this.kind = kind;
    this.amount =
        switch (kind) {
          case SPENT, PAID_OUT, MOVED_OUT -> amount.amount().negate();
          case SOLD, ADDED, PUT_BACK, MOVED_IN -> amount.amount();
        };
    this.balanceAfter = card.getBalance().amount();
    this.person = where.person();
    this.deviceId = where.deviceId();
  }

  /**
   * Money that changed hands for a card: it was sold, more was added, or the rest was paid out.
   *
   * @param card the card, after the change
   * @param kind which of the three
   * @param amount how much
   * @param where who did it and where
   * @param drawer the open drawer that the cash went in or came out of, or {@code null} for the
   *     restaurant's own card machine
   * @param reference the slip's number, or {@code null}
   * @return the entry, not yet saved
   */
  public static GiftCardEntry paid(
      GiftCard card,
      GiftCardEntryKind kind,
      Money amount,
      Where where,
      @Nullable DrawerSession drawer,
      @Nullable String reference) {
    GiftCardEntry entry = new GiftCardEntry(card, kind, amount, where);
    entry.way = drawer == null ? PaymentProvider.CARD_MACHINE : PaymentProvider.CASH;
    entry.drawerSessionId = drawer == null ? null : Objects.requireNonNull(drawer.getId());
    entry.reference = reference;
    return entry;
  }

  /**
   * A guest paid for a card on the website, or got some of that money back.
   *
   * @param card the card, its balance moved already
   * @param kind {@link GiftCardEntryKind#SOLD} or {@link GiftCardEntryKind#PAID_OUT}
   * @param amount how much
   * @param where the location whose payment account moved the money, and who did it
   * @return the entry, not saved yet
   */
  public static GiftCardEntry online(
      GiftCard card, GiftCardEntryKind kind, Money amount, Where where) {
    GiftCardEntry entry = new GiftCardEntry(card, kind, amount, where);
    entry.way = PaymentProvider.STRIPE;
    return entry;
  }

  /**
   * What a card paid for an order.
   *
   * @param card the card, after the change
   * @param payment the payment
   * @return the entry, not yet saved
   */
  public static GiftCardEntry spent(GiftCard card, Payment payment) {
    GiftCardEntry entry =
        new GiftCardEntry(
            card,
            GiftCardEntryKind.SPENT,
            payment.getAmount(),
            new Where(
                payment.getLocationId(),
                payment.getTakenBy().orElseThrow(),
                payment.getDeviceId().orElse(null)));
    entry.orderId = payment.getOrderId();
    entry.paymentId = Objects.requireNonNull(payment.getId(), "payment id");
    return entry;
  }

  /**
   * What a refund put back on a card.
   *
   * @param card the card, after the change
   * @param refund the refund
   * @param where who did it and where
   * @return the entry, not yet saved
   */
  public static GiftCardEntry putBack(GiftCard card, Refund refund, Where where) {
    GiftCardEntry entry =
        new GiftCardEntry(card, GiftCardEntryKind.PUT_BACK, refund.getAmount(), where);
    entry.orderId = refund.getOrderId();
    entry.refundId = Objects.requireNonNull(refund.getId(), "refund id");
    return entry;
  }

  /**
   * What moved from a lost card to the one that took its place.
   *
   * @param card the card, after the change
   * @param kind in or out
   * @param amount how much
   * @param other the other card
   * @param where who did it and where
   * @return the entry, not yet saved
   */
  public static GiftCardEntry moved(
      GiftCard card, GiftCardEntryKind kind, Money amount, GiftCard other, Where where) {
    GiftCardEntry entry = new GiftCardEntry(card, kind, amount, where);
    entry.otherCardId = Objects.requireNonNull(other.getId(), "card id");
    return entry;
  }

  /**
   * What happened.
   *
   * @return the kind
   */
  public GiftCardEntryKind getKind() {
    return kind;
  }

  /**
   * How much the balance changed by.
   *
   * @return the amount; negative for what came off
   */
  public BigDecimal getAmount() {
    return amount;
  }

  /**
   * What was left then.
   *
   * @return the balance
   */
  public BigDecimal getBalanceAfter() {
    return balanceAfter;
  }

  /**
   * How money changed hands.
   *
   * @return in cash or on the card machine, or empty when none did
   */
  public Optional<PaymentProvider> getWay() {
    return Optional.ofNullable(way);
  }

  /**
   * The order that the card paid for, or that money came back from.
   *
   * @return its id, or empty
   */
  public Optional<UUID> getOrderId() {
    return Optional.ofNullable(orderId);
  }

  /**
   * The payment that the card made.
   *
   * @return its id, or empty
   */
  public Optional<UUID> getPaymentId() {
    return Optional.ofNullable(paymentId);
  }

  /**
   * Where it happened.
   *
   * @return the location
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * Who did it.
   *
   * @return the staff member, or empty for the platform's own support
   */
  public Optional<UUID> getPerson() {
    return Optional.ofNullable(person);
  }

  /**
   * Who did something and where.
   *
   * @param locationId the location
   * @param person the staff member, or {@code null} for the platform's own support
   * @param deviceId the paired till, or {@code null} in the admin
   */
  public record Where(UUID locationId, @Nullable UUID person, @Nullable UUID deviceId) {}
}
