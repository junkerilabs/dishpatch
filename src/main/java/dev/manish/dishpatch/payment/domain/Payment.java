package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One attempt to collect an order's total through the location's payment provider (KAN-111). The
 * amount is copied from the order when the attempt starts, and changes only when a credit card
 * surcharge is charged just before the payment is confirmed (KAN-238).
 */
@Entity
@Table(name = "payments")
public class Payment extends TenantOwnedEntity {

  static final int MAX_FLAG_REASON = 500;

  /** Why a cancelled attempt that Stripe later reports as succeeded is flagged. */
  public static final String SUCCEEDED_AFTER_CANCEL =
      """
      Stripe reports this attempt succeeded after it was ended here as cancelled; \
      the money was collected and the order is paid.\
      """;

  @Column(nullable = false, updatable = false)
  private UUID orderId;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false, updatable = false)
  private int attempt;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private IntegrationProvider provider;

  @Column(nullable = false, updatable = false)
  private String externalId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private PaymentStatus status;

  // Changes only when a credit card surcharge is charged before confirmation (KAN-238).
  @Column(nullable = false)
  private BigDecimal amount;

  @Column(nullable = false, updatable = false)
  private String currency;

  private String flagReason;

  private Instant flaggedAt;

  private Instant flagResolvedAt;

  private UUID flagResolvedBy;

  private String flagResolution;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate. */
  protected Payment() {}

  private Payment(
      UUID orderId,
      UUID locationId,
      int attempt,
      String externalId,
      PaymentStatus status,
      Money amount) {
    if (attempt < 1) {
      throw new IllegalArgumentException("Attempts count from 1");
    }
    this.orderId = Objects.requireNonNull(orderId, "orderId");
    this.locationId = Objects.requireNonNull(locationId, "locationId");
    this.attempt = attempt;
    this.provider = IntegrationProvider.STRIPE;
    this.externalId = Objects.requireNonNull(externalId, "externalId");
    this.status = Objects.requireNonNull(status, "status");
    this.amount = amount.amount();
    this.currency = amount.currency().getCurrencyCode();
  }

  /**
   * Records a Stripe PaymentIntent created for an order.
   *
   * @param orderId the order
   * @param locationId the order's location
   * @param attempt which attempt this is, from 1
   * @param intentId the PaymentIntent id
   * @param status the PaymentIntent's status
   * @param amount the amount it collects
   * @return the payment, not yet saved
   */
  public static Payment stripe(
      UUID orderId,
      UUID locationId,
      int attempt,
      String intentId,
      PaymentStatus status,
      Money amount) {
    return new Payment(orderId, locationId, attempt, intentId, status, amount);
  }

  /**
   * Collects a new amount, the order's total once the paying card's surcharge is known (KAN-238).
   * Only an attempt still waiting for its card can change.
   *
   * @param latest the order's total
   * @throws IllegalStateException if the attempt is no longer waiting for a card, or the currency
   *     differs
   */
  public void reprice(Money latest) {
    Objects.requireNonNull(latest, "latest");
    if (!latest.currency().getCurrencyCode().equals(currency)) {
      throw new IllegalStateException("A payment keeps its currency");
    }
    if (status != PaymentStatus.REQUIRES_PAYMENT_METHOD
        && status != PaymentStatus.REQUIRES_CONFIRMATION) {
      throw new IllegalStateException("Only a payment waiting for its card can change its amount");
    }
    amount = latest.amount();
  }

  /**
   * Notes the provider's latest status. A succeeded or cancelled payment is finished, so a late
   * report of an earlier status, delivered out of order, changes nothing.
   *
   * @param latest the status the provider reports
   * @return true if the status changed
   */
  public boolean update(PaymentStatus latest) {
    Objects.requireNonNull(latest, "latest");
    if (status == latest || status.isTerminal()) {
      return false;
    }
    status = latest;
    return true;
  }

  /**
   * Flags the payment for staff, such as when the provider's report does not match the order or the
   * customer disputed it. The first flag is kept, so a repeat changes nothing, and the same report
   * arriving again after staff resolved it does not reopen it (KAN-257): only a different reason
   * reopens a resolved flag.
   *
   * @param reason why, in words for staff
   * @param at when it was found
   * @return true if the payment was not flagged before
   */
  public boolean flag(String reason, Instant at) {
    requireReason(reason);
    if (hasOpenFlag() || reason.equals(flagReason)) {
      // Already open, or the same report staff already resolved: neither reopens (KAN-257).
      return false;
    }
    this.flagReason = reason;
    this.flaggedAt = Objects.requireNonNull(at, "at");
    this.flagResolvedAt = null;
    this.flagResolvedBy = null;
    this.flagResolution = null;
    return true;
  }

  /**
   * Flags an attempt ended here as cancelled that the provider then reports as succeeded. The
   * payment stays cancelled, since a cancelled payment is final, and the flag tells staff the money
   * was collected anyway.
   *
   * @param at when the success arrived
   * @return true if this flagged the payment
   */
  public boolean flagSucceededAfterCancel(Instant at) {
    return status == PaymentStatus.CANCELED && flag(SUCCEEDED_AFTER_CANCEL, at);
  }

  /**
   * Flags the payment as disputed by the customer with their bank. Unlike {@link #flag}, a dispute
   * is never hidden behind an earlier flag: it takes the lead and keeps the earlier reason after
   * it, cut to fit, so staff see both. A repeat of the same dispute changes nothing.
   *
   * @param reason the dispute, in words for staff
   * @param at when the dispute arrived
   * @return true if the flag changed
   */
  public boolean flagDispute(String reason, Instant at) {
    if (!hasOpenFlag()) {
      if (flagReason != null && flagReason.startsWith(reason)) {
        // The same dispute staff already resolved does not reopen the flag (KAN-257).
        return false;
      }
      return flag(reason, at);
    }
    if (flagReason.startsWith(reason)) {
      return false;
    }
    requireReason(reason);
    String combined = "%s Earlier: %s".formatted(reason, flagReason);
    this.flagReason = combined.substring(0, Math.min(combined.length(), MAX_FLAG_REASON));
    this.flaggedAt = Objects.requireNonNull(at, "at");
    return true;
  }

  /**
   * Resolves the flag, recording who dealt with it and how (KAN-257). The flag reason is kept, so
   * the record of what was wrong stays.
   *
   * @param resolution what staff did, in words
   * @param by the staff member
   * @param at when
   * @return true if this resolved an open flag; false when there is none or it was resolved
   */
  public boolean resolveFlag(String resolution, UUID by, Instant at) {
    if (flagReason == null || flagResolvedAt != null) {
      return false;
    }
    requireReason(resolution);
    this.flagResolution = resolution.strip();
    this.flagResolvedBy = Objects.requireNonNull(by, "by");
    this.flagResolvedAt = Objects.requireNonNull(at, "at");
    return true;
  }

  /** Whether the payment has a flag staff still have to deal with. */
  public boolean hasOpenFlag() {
    return flagReason != null && flagResolvedAt == null;
  }

  private static void requireReason(String reason) {
    if (reason.isBlank() || reason.length() > MAX_FLAG_REASON) {
      throw new IllegalArgumentException("A flag needs a reason of at most 500 characters");
    }
  }

  /**
   * Why the payment was flagged for staff.
   *
   * @return the reason, or empty when it is not flagged
   */
  public Optional<String> getFlagReason() {
    return Optional.ofNullable(flagReason);
  }

  /**
   * When the payment was flagged.
   *
   * @return the time, or empty when it is not flagged
   */
  public Optional<Instant> getFlaggedAt() {
    return Optional.ofNullable(flaggedAt);
  }

  /** When the flag was resolved, or empty while it is open or was never raised. */
  public Optional<Instant> getFlagResolvedAt() {
    return Optional.ofNullable(flagResolvedAt);
  }

  /** Who resolved the flag, or empty while it is open. */
  public Optional<UUID> getFlagResolvedBy() {
    return Optional.ofNullable(flagResolvedBy);
  }

  /** How staff resolved the flag, or empty while it is open. */
  public Optional<String> getFlagResolution() {
    return Optional.ofNullable(flagResolution);
  }

  /**
   * Whether the customer can still complete this attempt. A cancelled attempt is finished and a new
   * attempt replaces it.
   *
   * @return false once cancelled
   */
  public boolean isLive() {
    return status != PaymentStatus.CANCELED;
  }

  /**
   * The order.
   *
   * @return the order id
   */
  public UUID getOrderId() {
    return orderId;
  }

  /**
   * The order's location.
   *
   * @return the location id
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * Which attempt this is.
   *
   * @return the attempt, from 1
   */
  public int getAttempt() {
    return attempt;
  }

  /**
   * The provider.
   *
   * @return the provider
   */
  public IntegrationProvider getProvider() {
    return provider;
  }

  /**
   * The provider's id for this attempt.
   *
   * @return such as a PaymentIntent id
   */
  public String getExternalId() {
    return externalId;
  }

  /**
   * The latest known status.
   *
   * @return the status
   */
  public PaymentStatus getStatus() {
    return status;
  }

  /**
   * The amount this attempt collects.
   *
   * @return the amount
   */
  public Money getAmount() {
    return new Money(amount, Currency.getInstance(currency));
  }
}
