package dev.manish.dishpatch.identity.domain;

import dev.manish.dishpatch.shared.persistence.TenantOwnedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

/**
 * One role held by one user, in the user's tenant. Created and removed only through {@link User}.
 */
@Entity
@Table(name = "user_roles")
public class UserRole extends TenantOwnedEntity {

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
