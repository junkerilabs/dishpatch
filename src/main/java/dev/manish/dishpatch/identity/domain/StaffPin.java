package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;

/**
 * A staff member's PIN for the restaurant's tills (KAN-363), kept as a keyed hash. The hash is the
 * same for the same digits in one restaurant, so a PIN names one person there.
 */
@Entity
@Table(name = "staff_pins")
public class StaffPin extends TenantOwnedEntity {

  @OneToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "user_id", nullable = false, updatable = false)
  private User user;

  /** Read by queries only. */
  @SuppressWarnings("UnusedVariable")
  @Column(nullable = false)
  private String pinHash;

  @Column(nullable = false)
  private Instant changedAt;

  /** For Hibernate, which creates instances when it loads rows. */
  protected StaffPin() {}

  /**
   * A person's first PIN.
   *
   * @param user the person
   * @param pinHash the keyed hash of the digits, as 64 lower-case hex digits
   * @param when the time
   */
  public StaffPin(User user, String pinHash, Instant when) {
    this.user = Objects.requireNonNull(user, "user");
    this.pinHash = Objects.requireNonNull(pinHash, "pinHash");
    this.changedAt = Objects.requireNonNull(when, "when");
  }

  /**
   * Whose PIN it is.
   *
   * @return the person
   */
  public User getUser() {
    return user;
  }

  /**
   * When the person last chose it.
   *
   * @return the time
   */
  public Instant getChangedAt() {
    return changedAt;
  }

  /**
   * Replaces the PIN.
   *
   * @param newHash the keyed hash of the new digits
   * @param when the time
   */
  public void change(String newHash, Instant when) {
    pinHash = Objects.requireNonNull(newHash, "newHash");
    changedAt = Objects.requireNonNull(when, "when");
  }
}
