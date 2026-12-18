package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.AuditedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.UUID;

/** One role held by one user. Created and removed only through {@link User}. */
@Entity
@Table(name = "user_roles")
public class UserRole extends AuditedEntity {

  // Mapped next to the user so the composite (tenant_id, user_id) key is written as a whole.
  @Column(nullable = false, updatable = false)
  private UUID tenantId;

  // Owns the user_id column for Hibernate; the domain reads roles through User.
  @SuppressWarnings("UnusedVariable")
  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "user_id", nullable = false, updatable = false)
  private User user;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false)
  private Role role;

  /** For Hibernate, which creates instances when it loads rows. */
  protected UserRole() {}

  /**
   * A role for a user, in the user's tenant.
   *
   * @param user the user who holds the role
   * @param role the role
   */
  UserRole(User user, Role role) {
    this.tenantId = user.getTenantId();
    this.user = user;
    this.role = role;
  }

  /**
   * The role held.
   *
   * @return the role
   */
  public Role getRole() {
    return role;
  }
}
