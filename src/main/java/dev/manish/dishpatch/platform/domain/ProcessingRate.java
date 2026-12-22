package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.platform.PlatformFeeErrorCode;
import dev.manish.dishpatch.pricing.ProcessingFee;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The card processor's rate and fixed fee (KAN-216), for the whole platform or agreed for one
 * location, and for every payment method or one. The most specific row in effect wins: location and
 * method, then location, then method, then the platform default.
 */
@Entity
@GlobalEntity(
    "mostly platform-wide prices kept by operators; a location's own row names its tenant")
@Table(name = "processing_rates")
public class ProcessingRate extends EffectiveDatedRow {

  /** Largest number of decimal places a rate keeps, as the column does. */
  static final int RATE_SCALE = 5;

  /** Longest payment method name, as the column allows. */
  static final int MAX_PAYMENT_METHOD = 40;

  @Column(updatable = false)
  private UUID tenantId;

  @Column(updatable = false)
  private UUID locationId;

  @Column(updatable = false)
  private String paymentMethod;

  @Column(nullable = false, updatable = false)
  private String currency;

  @Column(nullable = false)
  private BigDecimal rate;

  @Column(nullable = false)
  private BigDecimal fixedFee;

  /** For Hibernate, which creates instances when it loads rows. */
  protected ProcessingRate() {}

  /**
   * A new rate.
   *
   * @param scope where it applies: the platform or one location, and every method or one
   * @param fee the rate and fixed fee
   * @param effectiveFrom when it takes effect, not before now
   * @param createdBy the operator who added it
   * @param now the current time
   * @throws DomainException if the rate is not valid or the start has passed
   */
  public ProcessingRate(
      RateScope scope, ProcessingFee fee, Instant effectiveFrom, UUID createdBy, Instant now) {
    super(effectiveFrom, createdBy, now);
    Objects.requireNonNull(scope, "scope");
    this.tenantId = scope.location().map(LocationRef::tenantId).orElse(null);
    this.locationId = scope.location().map(LocationRef::locationId).orElse(null);
    this.paymentMethod = scope.paymentMethod().orElse(null);
    this.currency = fee.fixedFee().currency().getCurrencyCode();
    setFee(fee);
  }

  /**
   * Corrects a rate that has not taken effect yet. Where it applies and its currency stay.
   *
   * @param fee the rate and fixed fee
   * @param effectiveFrom when it takes effect, not before now
   * @param now the current time
   * @throws DomainException if the rate is in effect, or the new values are not valid
   */
  public void change(ProcessingFee fee, Instant effectiveFrom, Instant now) {
    reschedule(effectiveFrom, now);
    setFee(fee);
  }

  private void setFee(ProcessingFee fee) {
    if (!fee.fixedFee().currency().getCurrencyCode().equals(currency)) {
      throw new DomainException(
          PlatformFeeErrorCode.FEE_ROW_INVALID, "The fixed fee must be in %s.".formatted(currency));
    }
    if (fee.rate().stripTrailingZeros().scale() > RATE_SCALE) {
      throw new DomainException(
          PlatformFeeErrorCode.FEE_ROW_INVALID,
          "A rate keeps at most %d decimal places.".formatted(RATE_SCALE));
    }
    this.rate = fee.rate();
    this.fixedFee = fee.fixedFee().amount();
  }

  /**
   * The rate and fixed fee.
   *
   * @return the processing fee
   */
  public ProcessingFee getFee() {
    return new ProcessingFee(rate, new Money(fixedFee, Currency.getInstance(currency)));
  }

  /**
   * The currency the rate is for.
   *
   * @return the ISO 4217 code
   */
  public String getCurrency() {
    return currency;
  }

  /**
   * The location the rate was agreed for.
   *
   * @return the location, or empty for the platform's rate
   */
  public Optional<LocationRef> getLocation() {
    return locationId == null
        ? Optional.empty()
        : Optional.of(new LocationRef(tenantId, locationId));
  }

  /**
   * The payment method the rate is for.
   *
   * @return the method, such as {@code card}, or empty for every method
   */
  public Optional<String> getPaymentMethod() {
    return Optional.ofNullable(paymentMethod);
  }

  /**
   * A location, named with its tenant.
   *
   * @param tenantId the location's tenant
   * @param locationId the location
   */
  public record LocationRef(UUID tenantId, UUID locationId) {

    /** Checks both are present. */
    public LocationRef {
      Objects.requireNonNull(tenantId, "tenantId");
      Objects.requireNonNull(locationId, "locationId");
    }
  }

  /**
   * Where a rate applies.
   *
   * @param location the location it was agreed for, or empty for the platform
   * @param paymentMethod the payment method it is for, or empty for every method
   */
  public record RateScope(Optional<LocationRef> location, Optional<String> paymentMethod) {

    /**
     * Checks the parts.
     *
     * @throws DomainException if the payment method is blank or too long
     */
    public RateScope {
      Objects.requireNonNull(location, "location");
      Objects.requireNonNull(paymentMethod, "paymentMethod");
      if (paymentMethod.filter(m -> m.isBlank() || m.length() > MAX_PAYMENT_METHOD).isPresent()) {
        throw new DomainException(
            PlatformFeeErrorCode.FEE_ROW_INVALID,
            "A payment method name has 1 to %d characters.".formatted(MAX_PAYMENT_METHOD));
      }
    }
  }
}
