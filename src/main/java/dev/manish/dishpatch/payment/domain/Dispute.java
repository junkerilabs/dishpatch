package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.Money;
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
 * A dispute a customer opened with their bank against a card payment (KAN-223), as Stripe last
 * reported it. Once it closes it stays closed. A lost dispute owes the restaurant what is left of
 * the Dishpatch fee; that is settled once and never taken back.
 */
@Entity
@Table(name = "disputes")
public class Dispute extends TenantOwnedEntity {

  static final int MAX_REASON = 100;

  @Column(nullable = false, updatable = false)
  private UUID paymentId;

  @Column(nullable = false, updatable = false)
  private UUID orderId;

  @Column(nullable = false, updatable = false)
  private UUID locationId;

  @Column(nullable = false, updatable = false)
  private String externalId;

  @Column(nullable = false, updatable = false)
  private String chargeId;

  @Column(nullable = false)
  private BigDecimal amount;

  @Column(nullable = false, updatable = false)
  private String currency;

  @Column(nullable = false)
  private String reason;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false)
  private DisputeStatus status;

  private Instant evidenceDueBy;

  @Enumerated(EnumType.STRING)
  private DisputeOutcome outcome;

  private Instant closedAt;

  @Column(nullable = false)
  private BigDecimal feeReturned;

  private String feeRefundId;

  private Instant feeSettledAt;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate. */
  protected Dispute() {}

  private Dispute(Payment payment, ReportedDispute reported) {
    this.paymentId = Objects.requireNonNull(payment.getId(), "payment id");
    this.orderId = payment.getOrderId();
    this.locationId = payment.getLocationId();
    this.externalId = reported.disputeId();
    this.chargeId = reported.chargeId();
    this.currency = reported.currency().getCurrencyCode();
    this.feeReturned = BigDecimal.ZERO.setScale(reported.currency().getDefaultFractionDigits());
  }

  /**
   * Records a dispute Stripe reported for the first time, at whatever stage it has reached.
   *
   * @param payment the disputed payment
   * @param reported what Stripe reports
   * @param at when the report was applied, the closing time if it already closed
   * @return the dispute, not yet saved
   */
  public static Dispute open(Payment payment, ReportedDispute reported, Instant at) {
    Dispute dispute = new Dispute(payment, reported);
    dispute.report(reported, at);
    return dispute;
  }

  /**
   * Notes Stripe's latest report. A closed dispute stays closed, so a late report of an earlier
   * stage, delivered out of order, changes nothing.
   *
   * @param reported what Stripe reports
   * @param at when the report was applied, the closing time if it closes the dispute
   * @return true if anything changed
   * @throws IllegalArgumentException when the report is about another dispute
   */
  public boolean report(ReportedDispute reported, Instant at) {
    Objects.requireNonNull(at, "at");
    if (!externalId.equals(reported.disputeId())) {
      throw new IllegalArgumentException("The report is about another dispute");
    }
    if (outcome != null) {
      return false;
    }
    BigDecimal latestAmount = reported.amount().amount();
    String latestReason = reason(reported.reason());
    Instant latestDue = reported.evidenceDueBy().orElse(null);
    final boolean changed =
        status != reported.status()
            || amount == null
            || amount.compareTo(latestAmount) != 0
            || !latestReason.equals(reason)
            || !Objects.equals(evidenceDueBy, latestDue);
    status = reported.status();
    amount = latestAmount;
    reason = latestReason;
    evidenceDueBy = latestDue;
    reported
        .status()
        .outcome()
        .ifPresent(ended -> {
          outcome = ended;
          closedAt = at;
        });
    return changed;
  }

  private static String reason(String reported) {
    String trimmed = reported.strip();
    if (trimmed.isEmpty()) {
      return "unknown";
    }
    return trimmed.length() > MAX_REASON ? trimmed.substring(0, MAX_REASON) : trimmed;
  }

  /**
   * Whether Dishpatch still has to settle its fee for this dispute: it was lost and nothing was
   * decided yet.
   *
   * @return true when the fee is still to be returned
   */
  public boolean owesFee() {
    return outcome == DisputeOutcome.LOST && feeSettledAt == null;
  }

  /**
   * Records what Dishpatch returned of its fee. It is decided once; a repeat changes nothing.
   *
   * @param returned what went back to the restaurant, zero when nothing was left
   * @param refundId the provider's id for the fee refund, empty when nothing went back
   * @param at when it was settled
   * @return true if the fee was still owed
   * @throws IllegalStateException if the dispute was not lost
   */
  public boolean settleFee(Money returned, Optional<String> refundId, Instant at) {
    if (outcome != DisputeOutcome.LOST) {
      throw new IllegalStateException("Only a lost dispute returns the Dishpatch fee");
    }
    if (feeSettledAt != null) {
      return false;
    }
    if (!returned.currency().getCurrencyCode().equals(currency) || returned.isNegative()) {
      throw new IllegalArgumentException("The returned fee is in the dispute's currency");
    }
    feeReturned = returned.amount();
    feeRefundId = refundId.orElse(null);
    feeSettledAt = Objects.requireNonNull(at, "at");
    return true;
  }

  /**
   * The disputed payment.
   *
   * @return the payment
   */
  public UUID getPaymentId() {
    return paymentId;
  }

  /**
   * The disputed payment's order.
   *
   * @return the order
   */
  public UUID getOrderId() {
    return orderId;
  }

  /**
   * The order's location.
   *
   * @return the location
   */
  public UUID getLocationId() {
    return locationId;
  }

  /**
   * The provider's id for the dispute.
   *
   * @return such as {@code dp_123}
   */
  public String getExternalId() {
    return externalId;
  }

  /**
   * The provider's id for the disputed charge.
   *
   * @return such as {@code ch_123}
   */
  public String getChargeId() {
    return chargeId;
  }

  /**
   * The disputed amount.
   *
   * @return the amount
   */
  public Money getAmount() {
    return new Money(amount, Currency.getInstance(currency));
  }

  /**
   * The provider's reason code.
   *
   * @return such as {@code fraudulent}
   */
  public String getReason() {
    return reason;
  }

  /**
   * Where the dispute stands.
   *
   * @return the status
   */
  public DisputeStatus getStatus() {
    return status;
  }

  /**
   * When the restaurant's evidence is due.
   *
   * @return the deadline, or empty when Stripe gave none
   */
  public Optional<Instant> getEvidenceDueBy() {
    return Optional.ofNullable(evidenceDueBy);
  }

  /**
   * How the dispute ended.
   *
   * @return the outcome, or empty while it is open
   */
  public Optional<DisputeOutcome> getOutcome() {
    return Optional.ofNullable(outcome);
  }

  /**
   * When the dispute closed.
   *
   * @return the time, or empty while it is open
   */
  public Optional<Instant> getClosedAt() {
    return Optional.ofNullable(closedAt);
  }

  /**
   * What Dishpatch returned of its fee.
   *
   * @return the amount; zero unless a lost dispute returned some
   */
  public Money getFeeReturned() {
    return new Money(feeReturned, Currency.getInstance(currency));
  }

  /**
   * The provider's id for the fee refund.
   *
   * @return such as {@code fr_123}, or empty when nothing went back
   */
  public Optional<String> getFeeRefundId() {
    return Optional.ofNullable(feeRefundId);
  }
}
