package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/** A restaurant's sign-in rules for its staff (KAN-182). There is at most one row per tenant. */
@Entity
@Table(name = "staff_sign_in_settings")
public class StaffSignInSettings extends TenantOwnedEntity {

  @Column(nullable = false)
  private boolean secondFactorRequired;

  @Version private long version; // skipcq: JAVA-E1065 maintained by Hibernate

  /** The rules a restaurant starts with: the second step is each person's choice. */
  public StaffSignInSettings() {
    // Everything keeps its default. Hibernate also uses this constructor.
  }

  /**
   * Whether every staff member needs an authenticator app.
   *
   * @return true when required
   */
  public boolean isSecondFactorRequired() {
    return secondFactorRequired;
  }

  /**
   * Chooses whether every staff member needs an authenticator app.
   *
   * @param required true to require it
   */
  public void requireSecondFactor(boolean required) {
    this.secondFactorRequired = required;
  }
}
