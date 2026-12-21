package dev.manish.dishpatch.loyalty.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/**
 * The tenant's loyalty program: whether it is on, its signup bonus, and its {@link ProgramTerms}.
 * One row per tenant, created with the defaults the first time it is read; the program stays off
 * until an owner enables it.
 *
 * <p>Not final: Hibernate subclasses it for lazy references.
 */
@Entity
@Table(name = "loyalty_settings")
public class LoyaltySettings extends TenantOwnedEntity {

  @Column(nullable = false)
  private boolean enabled;

  @Column(nullable = false)
  private int signupBonus;

  @Embedded private ProgramTerms terms;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** For Hibernate, which creates instances when it loads rows. */
  protected LoyaltySettings() {}

  private LoyaltySettings(ProgramTerms terms) {
    this.terms = terms;
  }

  /**
   * The settings a tenant starts with: the program off, no signup bonus and the default terms.
   *
   * @return new settings, not yet saved
   */
  public static LoyaltySettings defaults() {
    return new LoyaltySettings(ProgramTerms.DEFAULTS);
  }

  /**
   * Whether the program is on. While it is off, orders earn nothing and points cannot be spent.
   *
   * @return true when on
   */
  public boolean isEnabled() {
    return enabled;
  }

  /**
   * The points a member gets once, with their first order that earns points.
   *
   * @return the bonus, zero for none
   */
  public int getSignupBonus() {
    return signupBonus;
  }

  /**
   * The rules for earning, paying with points, tiers and expiry.
   *
   * @return the terms
   */
  public ProgramTerms terms() {
    return terms;
  }
}
