package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.Role;
import java.io.Serial;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;

/**
 * The account a sign-in names, as Spring Security's {@link User} plus the ids a token needs.
 * Authorities are the role names with the {@code ROLE_} prefix, as access tokens grant them.
 */
public final class SignInUser extends User {

  @Serial private static final long serialVersionUID = 1L;

  private final UUID id;
  private final UUID tenantId;
  private final boolean emailVerified;
  private final long tokenVersion;
  private final EnumSet<Role> roles = EnumSet.noneOf(Role.class);

  /**
   * The account as loaded for one sign-in.
   *
   * @param id the user id
   * @param tenantId the user's tenant
   * @param email the normalized email
   * @param passwordHash the encoded password
   * @param enabled false when the account is disabled
   * @param locked true while too many wrong passwords lock the account
   * @param emailVerified true once the user proved they own the email
   * @param roles the roles the user holds
   * @param tokenVersion the account's token version, named in issued access tokens (KAN-249)
   */
  public SignInUser(
      UUID id,
      UUID tenantId,
      String email,
      String passwordHash,
      boolean enabled,
      boolean locked,
      boolean emailVerified,
      Set<Role> roles,
      long tokenVersion) {
    super(
        email,
        passwordHash,
        enabled,
        true,
        true,
        !locked,
        roles.stream().map(role -> new SimpleGrantedAuthority("ROLE_" + role.name())).toList());
    this.id = Objects.requireNonNull(id, "id");
    this.tenantId = Objects.requireNonNull(tenantId, "tenantId");
    this.emailVerified = emailVerified;
    this.tokenVersion = tokenVersion;
    this.roles.addAll(roles);
  }

  /**
   * The account, with token version zero.
   *
   * @param id the user id
   * @param tenantId the user's tenant
   * @param email the normalized email
   * @param passwordHash the encoded password
   * @param enabled false when the account is disabled
   * @param locked true while too many wrong passwords lock the account
   * @param emailVerified true once the user proved they own the email
   * @param roles the roles the user holds
   */
  public SignInUser(
      UUID id,
      UUID tenantId,
      String email,
      String passwordHash,
      boolean enabled,
      boolean locked,
      boolean emailVerified,
      Set<Role> roles) {
    this(id, tenantId, email, passwordHash, enabled, locked, emailVerified, roles, 0);
  }

  /**
   * The account's token version (KAN-249).
   *
   * @return the version issued access tokens name
   */
  public long getTokenVersion() {
    return tokenVersion;
  }

  /**
   * The user id, the subject of the tokens issued at sign-in.
   *
   * @return the id
   */
  public UUID getId() {
    return id;
  }

  /**
   * The user's tenant.
   *
   * @return the tenant id
   */
  public UUID getTenantId() {
    return tenantId;
  }

  /**
   * Whether the user proved they own their sign-in email, as the access token's {@code
   * email_verified} claim carries it.
   *
   * @return true once verified
   */
  public boolean isEmailVerified() {
    return emailVerified;
  }

  /**
   * The role names, as the access token's {@code roles} claim carries them.
   *
   * @return the names, sorted
   */
  public List<String> roleNames() {
    return roles.stream().map(Role::name).sorted().toList();
  }

  /**
   * Whether the user works for the restaurant rather than ordering from it.
   *
   * @return true when the user holds any staff role
   */
  public boolean isStaff() {
    return roles.stream().anyMatch(role -> role != Role.CUSTOMER);
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof SignInUser user && super.equals(user) && id.equals(user.id);
  }

  @Override
  public int hashCode() {
    return Objects.hash(super.hashCode(), id);
  }
}
