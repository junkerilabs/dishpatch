package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.platform.PlatformFeeErrorCode;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Currency;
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

  @Column(nullable = false)
  private BigDecimal dishpatchFee;

  /** For Hibernate, which creates instances when it loads rows. */
  protected PlatformFeeTier() {}

  /**
   * A new tier.
   *
   * @param foodSubtotalFrom the lowest food subtotal the tier covers
   * @param dishpatchFee the Dishpatch fee for those orders
   * @param effectiveFrom when it takes effect, not before now
   * @param createdBy the operator who added it
   * @param now the current time
   * @throws DomainException if the amounts are negative or in two currencies, or the start has
   *     passed
   */
  public PlatformFeeTier(
      Money foodSubtotalFrom,
      Money dishpatchFee,
      Instant effectiveFrom,
      UUID createdBy,
      Instant now) {
    super(effectiveFrom, createdBy, now);
    this.currency = foodSubtotalFrom.currency().getCurrencyCode();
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
      Money foodSubtotalFrom, Money dishpatchFee, Instant effectiveFrom, Instant now) {
    reschedule(effectiveFrom, now);
    setAmounts(foodSubtotalFrom, dishpatchFee);
  }

  private void setAmounts(Money foodSubtotalFrom, Money dishpatchFee) {
    if (!foodSubtotalFrom.currency().getCurrencyCode().equals(currency)
        || !dishpatchFee.currency().getCurrencyCode().equals(currency)) {
      throw new DomainException(
          PlatformFeeErrorCode.FEE_ROW_INVALID, "Every amount must be in %s.".formatted(currency));
    }
    if (foodSubtotalFrom.isNegative() || dishpatchFee.isNegative()) {
      throw new DomainException(
          PlatformFeeErrorCode.FEE_ROW_INVALID, "Amounts cannot be negative.");
    }
    this.foodSubtotalFrom = foodSubtotalFrom.amount();
    this.dishpatchFee = dishpatchFee.amount();
  }

  /**
   * The currency the tier is for.
   *
   * @return the ISO 4217 code
   */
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
  public Money getDishpatchFee() {
    return new Money(dishpatchFee, Currency.getInstance(currency));
  }
}
