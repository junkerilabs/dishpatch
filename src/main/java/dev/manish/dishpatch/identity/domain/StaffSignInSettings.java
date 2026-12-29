package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.util.Objects;
import java.util.Optional;

/** A restaurant's sign-in rules for its staff (KAN-182). There is at most one row per tenant. */
@Entity
@Table(name = "staff_sign_in_settings")
public class StaffSignInSettings extends TenantOwnedEntity {

  @Column(nullable = false)
  private boolean secondFactorRequired;

  private String pinKeyCiphertext;

  @Column(nullable = false)
  private boolean programsAllowed;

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
   * The key the restaurant's staff PINs are hashed with (KAN-363).
   *
   * @return the key, encrypted, or empty before the first PIN
   */
  public Optional<String> getPinKeyCiphertext() {
    return Optional.ofNullable(pinKeyCiphertext);
  }

  /**
   * Keeps the key the restaurant's staff PINs are hashed with.
   *
   * @param ciphertext the key, encrypted
   */
  public void keepPinKey(String ciphertext) {
    this.pinKeyCiphertext = Objects.requireNonNull(ciphertext, "ciphertext");
  }

  /**
   * Chooses whether every staff member needs an authenticator app.
   *
   * @param required true to require it
   */
  public void requireSecondFactor(boolean required) {
    this.secondFactorRequired = required;
  }

  /**
   * Whether the restaurant's owners and managers may let outside programs in (KAN-372).
   *
   * @return true once an owner turned it on
   */
  public boolean isProgramsAllowed() {
    return programsAllowed;
  }

  /**
   * Chooses whether the restaurant's owners and managers may let outside programs in.
   *
   * @param allowed true to allow it
   */
  public void allowPrograms(boolean allowed) {
    this.programsAllowed = allowed;
  }
}
