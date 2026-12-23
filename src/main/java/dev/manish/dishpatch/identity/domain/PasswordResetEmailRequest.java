package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.util.Objects;
import java.util.UUID;

/**
 * One accepted request for a password reset email (KAN-251). The row is written in the request
 * transaction, under the user's row lock, before the email task is scheduled, so the hourly cap
 * counts requests as they are accepted instead of token rows the async email task creates later.
 */
@Entity
@Table(name = "password_reset_email_requests")
public class PasswordResetEmailRequest extends TenantOwnedEntity {

  @Column(nullable = false, updatable = false)
  private UUID userId;

  /** For Hibernate, which creates instances when it loads rows. */
  protected PasswordResetEmailRequest() {}

  /**
   * A request accepted now, in the current tenant.
   *
   * @param userId the account the reset email is for
   */
  public PasswordResetEmailRequest(UUID userId) {
    this.userId = Objects.requireNonNull(userId, "userId");
  }

  /**
   * The account the reset email is for.
   *
   * @return the user id
   */
  public UUID getUserId() {
    return userId;
  }
}
