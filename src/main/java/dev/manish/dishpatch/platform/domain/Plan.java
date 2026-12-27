package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import dev.manish.dishpatch.shared.persistence.GlobalEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.Objects;

/**
 * A plan the platform offers restaurants, such as {@code starter} (KAN-162). It names and prices
 * what a location is on; it limits nothing yet.
 */
@Entity
@GlobalEntity("plans are the platform's offer to every tenant; operators manage them")
@Table(name = "plans")
public class Plan extends AuditedEntity {

  @Column(nullable = false, updatable = false)
  private String code;

  @Column(nullable = false)
  private String name;

  @Column(nullable = false)
  private BigDecimal price;

  @Column(nullable = false)
  private Currency currency;

  @Column(nullable = false)
  private int trialDays;

  @Column(nullable = false)
  private boolean active;

  @Column(nullable = false, updatable = false)
  private boolean waivesDishpatchFee;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected Plan() {}

  /**
   * A new, active plan.
   *
   * @param code the plan's fixed name in lower-case letters, digits and hyphens, checked by the
   *     database
   * @param terms its name, price and trial
   * @param waivesDishpatchFee whether locations on it pay no Dishpatch fee, fixed from then on so
   *     that changing a plan never changes the fees of restaurants already on it (KAN-233)
   */
  public Plan(String code, Terms terms, boolean waivesDishpatchFee) {
    this.code = Objects.requireNonNull(code, "code");
    this.waivesDishpatchFee = waivesDishpatchFee;
    this.active = true;
    apply(terms);
  }

  /**
   * Changes the plan's name, price and trial; locations already on it keep it.
   *
   * @param terms the new terms
   */
  public void change(Terms terms) {
    apply(terms);
  }

  private void apply(Terms terms) {
    Objects.requireNonNull(terms, "terms");
    this.name = terms.name();
    this.price = terms.price();
    this.currency = terms.currency();
    this.trialDays = terms.trialDays();
  }

  /**
   * Offers the plan to new locations or stops offering it.
   *
   * @param active whether operators may put locations on it
   */
  public void offer(boolean active) {
    this.active = active;
  }

  /**
   * The plan's fixed name.
   *
   * @return the code
   */
  public String getCode() {
    return code;
  }

  /**
   * The plan's name, price and trial.
   *
   * @return the terms
   */
  public Terms getTerms() {
    return new Terms(name, price, currency, trialDays);
  }

  /**
   * Whether operators may put locations on it.
   *
   * @return true while offered
   */
  public boolean isActive() {
    return active;
  }

  /**
   * Whether locations on it pay no Dishpatch fee.
   *
   * @return true when the plan waives the fee
   */
  public boolean waivesDishpatchFee() {
    return waivesDishpatchFee;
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
   * A plan's name, price and trial.
   *
   * @param name the name people read
   * @param price the price per location and billing period, at the currency's scale
   * @param currency the currency
   * @param trialDays how many days a new location's free trial lasts
   */
  public record Terms(String name, BigDecimal price, Currency currency, int trialDays) {

    /**
     * Checks the terms and sets the price to the currency's scale.
     *
     * @throws IllegalArgumentException when the name is blank or too long, the price negative or
     *     finer than the currency allows, or the trial outside 0 to 365 days
     */
    public Terms {
      Objects.requireNonNull(currency, "currency");
      if (name == null || name.isBlank() || name.strip().length() > 80) {
        throw new IllegalArgumentException("A plan's name has 1 to 80 characters");
      }
      name = name.strip();
      if (price == null || price.signum() < 0) {
        throw new IllegalArgumentException("A plan's price is zero or more");
      }
      int scale = CurrencyPolicy.priceScale(currency);
      if (price.stripTrailingZeros().scale() > scale) {
        throw new IllegalArgumentException(
            "The price has more decimals than %s has".formatted(currency));
      }
      price = price.setScale(scale);
      if (trialDays < 0 || trialDays > 365) {
        throw new IllegalArgumentException("A trial lasts 0 to 365 days");
      }
    }
  }
}
