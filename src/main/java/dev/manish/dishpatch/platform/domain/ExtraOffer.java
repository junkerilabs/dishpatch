package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.Objects;

/**
 * What an extra costs a restaurant that adds it from now on (KAN-412). There is one for each extra,
 * made by the migration; operators only change it.
 */
@Entity
@GlobalEntity("extras are the platform's offer to every tenant; operators manage them")
@Table(name = "extra_offers")
public class ExtraOffer extends AuditedEntity {

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private Extra extra;

  @Column(nullable = false)
  private BigDecimal monthlyPrice;

  @Column(nullable = false)
  private BigDecimal setupFee;

  @Column(nullable = false)
  private Currency currency;

  @Column(nullable = false)
  private int trialDays;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected ExtraOffer() {}

  /**
   * Changes what it costs. Restaurants that have the extra keep the price they have.
   *
   * @param terms the new terms
   */
  public void change(Terms terms) {
    this.monthlyPrice = terms.monthlyPrice();
    this.setupFee = terms.setupFee();
    this.currency = terms.currency();
    this.trialDays = terms.trialDays();
  }

  /**
   * The extra.
   *
   * @return which one
   */
  public Extra getExtra() {
    return extra;
  }

  /**
   * What it costs.
   *
   * @return the terms
   */
  public Terms getTerms() {
    return new Terms(monthlyPrice, setupFee, currency, trialDays);
  }

  /**
   * The version an {@code If-Match} names.
   *
   * @return the version
   */
  public long getVersion() {
    return version;
  }

  /**
   * What an extra costs.
   *
   * @param monthlyPrice the price of each month, at the currency's scale
   * @param setupFee what is paid once, when it is first turned on
   * @param currency the currency of both
   * @param trialDays how many days a free trial lasts unless the operator says otherwise
   */
  public record Terms(
      BigDecimal monthlyPrice, BigDecimal setupFee, Currency currency, int trialDays) {

    /**
     * Checks the terms and sets both amounts to the currency's scale.
     *
     * @throws IllegalArgumentException when an amount is negative or finer than the currency
     *     allows, or the trial is outside 0 to 365 days
     */
    public Terms {
      Objects.requireNonNull(currency, "currency");
      monthlyPrice = CurrencyPolicy.price(monthlyPrice, currency);
      setupFee = CurrencyPolicy.price(setupFee, currency);
      if (trialDays < 0 || trialDays > 365) {
        throw new IllegalArgumentException("A trial lasts 0 to 365 days");
      }
    }
  }
}
