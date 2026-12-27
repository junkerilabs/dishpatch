package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.UUID;

/** One of a staff member's unused recovery codes (KAN-182), stored as a password hash. */
@Entity
@Table(name = "user_recovery_codes")
public class UserRecoveryCode extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID userId;

  @Column(nullable = false, updatable = false)
  private String codeHash;

  /** For Hibernate, which creates instances when it loads rows. */
  protected UserRecoveryCode() {}

  /**
   * A new code.
   *
   * @param userId the person
   * @param codeHash the code's hash
   */
  public UserRecoveryCode(UUID userId, String codeHash) {
    this.userId = Objects.requireNonNull(userId, "userId");
    this.codeHash = Objects.requireNonNull(codeHash, "codeHash");
  }

  /**
   * The person.
   *
   * @return the user id
   */
  public UUID getUserId() {
    return userId;
  }

  /**
   * The code's hash.
   *
   * @return the hash
   */
  public String getCodeHash() {
    return codeHash;
  }
}
