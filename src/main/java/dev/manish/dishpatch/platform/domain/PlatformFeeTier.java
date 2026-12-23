package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.platform.PlatformFeeErrorCode;
import dev.manish.dishpatch.platform.domain.ProcessingRate.LocationRef;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
import java.util.Optional;
import java.util.UUID;

/**
 * One Dishpatch fee tier (KAN-216): orders whose food subtotal after discounts is at least {@link
 * #getFoodSubtotalFrom()} pay {@link #getDishpatchFee()}. Tax, tip, delivery and customer fees
 * never move an order into another tier (product owner, Dec 21). The tiers in effect for a currency
 * are the rows with its latest start.
 */
@Entity
@GlobalEntity("Dishpatch's own prices, the same for every tenant and kept by platform operators")
@Table(name = "platform_fee_tiers")
public class PlatformFeeTier extends EffectiveDatedRow {

  @Column(nullable = false, updatable = false)
  private String currency;

  @Column(nullable = false)
  private BigDecimal foodSubtotalFrom;

  /** Empty only on a location's row that sends it back to the platform default (KAN-237). */
  private BigDecimal dishpatchFee;

  @Column(updatable = false)
  private UUID tenantId;

  @Column(updatable = false)
  private UUID locationId;

  /** For Hibernate, which creates instances when it loads rows. */
  protected PlatformFeeTier() {}

  /**
   * A new platform tier.
   *
   * @param foodSubtotalFrom the lowest food subtotal the tier covers
   * @param dishpatchFee the Dishpatch fee for those orders
   * @param effectiveFrom when it takes effect
   * @param createdBy the operator adding it
   * @param now the time now
   */
  public PlatformFeeTier(
      Money foodSubtotalFrom,
      Money dishpatchFee,
      Instant effectiveFrom,
      UUID createdBy,
      Instant now) {
    this(
        Optional.empty(),
        foodSubtotalFrom,
        Optional.of(dishpatchFee),
        effectiveFrom,
        createdBy,
        now);
  }

  /**
   * A new tier for the platform or for one location (KAN-237).
   *
   * @param location the location the tier is for, or empty for the platform default
   * @param foodSubtotalFrom the lowest food subtotal the tier covers
   * @param dishpatchFee the Dishpatch fee for those orders; empty only for a location, to go back
   *     to the platform default from this row's start
   * @param effectiveFrom when it takes effect
   * @param createdBy the operator adding it
   * @param now the time now
   */
  public PlatformFeeTier(
      Optional<LocationRef> location,
      Money foodSubtotalFrom,
      Optional<Money> dishpatchFee,
      Instant effectiveFrom,
      UUID createdBy,
      Instant now) {
    super(effectiveFrom, createdBy, now);
    this.currency = foodSubtotalFrom.currency().getCurrencyCode();
    this.tenantId = location.map(LocationRef::tenantId).orElse(null);
    this.locationId = location.map(LocationRef::locationId).orElse(null);
    setAmounts(foodSubtotalFrom, dishpatchFee);
  }

  /**
   * Corrects a tier that has not taken effect yet. Its currency stays.
   *
   * @param foodSubtotalFrom the lowest food subtotal the tier covers
   * @param dishpatchFee the Dishpatch fee for those orders
   * @param effectiveFrom when it takes effect, not before now
   * @param now the current time
   * @throws DomainException if the tier is in effect, or the new values are not valid
   */
  public void change(
      Money foodSubtotalFrom, Optional<Money> dishpatchFee, Instant effectiveFrom, Instant now) {
    reschedule(effectiveFrom, now);
    setAmounts(foodSubtotalFrom, dishpatchFee);
  }

  private void setAmounts(Money foodSubtotalFrom, Optional<Money> dishpatchFee) {
    if (dishpatchFee.isEmpty() && locationId == null) {
      throw new DomainException(
          PlatformFeeErrorCode.FEE_ROW_INVALID, "A platform tier needs a Dishpatch fee.");
    }
    Money fee = dishpatchFee.orElse(foodSubtotalFrom);
    if (!foodSubtotalFrom.currency().getCurrencyCode().equals(currency)
        || !fee.currency().getCurrencyCode().equals(currency)) {
      throw new DomainException(
          PlatformFeeErrorCode.FEE_ROW_INVALID, "Every amount must be in %s.".formatted(currency));
    }
    if (foodSubtotalFrom.isNegative() || fee.isNegative()) {
      throw new DomainException(
          PlatformFeeErrorCode.FEE_ROW_INVALID, "Amounts cannot be negative.");
    }
    this.foodSubtotalFrom = foodSubtotalFrom.amount();
    this.dishpatchFee = dishpatchFee.map(Money::amount).orElse(null);
  }

  public String getCurrency() {
    return currency;
  }

  /**
   * The lowest food subtotal, after discounts, the tier covers.
   *
   * @return the threshold
   */
  public Money getFoodSubtotalFrom() {
    return new Money(foodSubtotalFrom, Currency.getInstance(currency));
  }

  /**
   * The Dishpatch fee for orders in this tier.
   *
   * @return the fee
   */
  public Optional<Money> getDishpatchFee() {
    return Optional.ofNullable(dishpatchFee)
        .map(fee -> new Money(fee, Currency.getInstance(currency)));
  }

  /**
   * The location the tier is for.
   *
   * @return the location, or empty for a platform tier
   */
  public Optional<LocationRef> getLocation() {
    return locationId == null
        ? Optional.empty()
        : Optional.of(new LocationRef(tenantId, locationId));
  }
}
