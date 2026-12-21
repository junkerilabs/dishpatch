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
import java.util.Currency;
import java.util.Objects;
import java.util.UUID;

/**
 * One attempt to collect an order's total through the location's payment provider (KAN-111). The
 * amount is copied from the order when the attempt starts and never changes.
 */
@Entity
@Table(name = "payments")
public class Payment extends TenantOwnedEntity {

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

  @Column(nullable = false, updatable = false)
  private BigDecimal amount;

  @Column(nullable = false, updatable = false)
  private String currency;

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
   * Notes the provider's latest status.
   *
   * @param latest the status the provider reports
   */
  public void update(PaymentStatus latest) {
    this.status = Objects.requireNonNull(latest, "latest");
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
