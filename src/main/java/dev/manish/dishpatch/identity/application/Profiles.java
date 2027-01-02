package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.identity.infrastructure.UserRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.util.List;
import java.util.UUID;
import org.springframework.transaction.annotation.Transactional;

/** The signed-in user's own profile (KAN-63): reading it, and changing the fields a user may. */
public class Profiles {

  private final UserRepository users;

  /**
   * Creates the use cases.
   *
   * @param users the user table
   */
  public Profiles(UserRepository users) {
    this.users = users;
  }

  /**
   * Reads the signed-in user.
   *
   * @param userId the user, from the access token
   * @return the profile
   * @throws DomainException with {@link IdentityErrorCode#INVALID_CREDENTIALS} when the account is
   *     gone or disabled
   */
  @Transactional(readOnly = true)
  public Profile get(UUID userId) {
    return Profile.of(activeUser(userId));
  }

  /**
   * Changes the signed-in user's name or phone, when they hold the current version.
   *
   * @param userId the user, from the access token
   * @param precondition the version the caller read
   * @param changes what to change
   * @return the profile after the change
   * @throws DomainException with {@link IdentityErrorCode#INVALID_CREDENTIALS} when the account is
   *     gone or disabled, or a precondition code when the caller's version is stale
   */
  @Transactional
  public Profile update(UUID userId, IfMatch precondition, Changes changes) {
    User user = activeUser(userId);
    precondition.check(user.getVersion());
    if (changes.name() != null) {
      user.rename(changes.name());
    }
    if (changes.phoneGiven()) {
      user.changePhone(changes.phone());
    }
    return Profile.of(users.saveAndFlush(user));
  }

  /**
   * What to change on a profile.
   *
   * @param name the new name, or {@code null} to keep it
   * @param phoneGiven whether the phone changes; false keeps it
   * @param phone the new phone in E.164 form, or {@code null} to remove it
   */
  public record Changes(String name, boolean phoneGiven, String phone) {}

  /**
   * What a user sees of their own account. It never carries the password hash, tokens, lockout
   * state or other internal fields.
   *
   * @param id the user id
   * @param email the sign-in email
   * @param emailVerified whether the user proved they own the email
   * @param name the name people read
   * @param phone the phone number in E.164 form, or {@code null} when they gave none
   * @param roles the roles the user holds, in a fixed order
   * @param seesPay whether the user may see what people earn
   * @param version the row's optimistic-lock version, for the {@code ETag}
   */
  public record Profile(
      UUID id,
      String email,
      boolean emailVerified,
      String name,
      String phone,
      List<Role> roles,
      boolean seesPay,
      long version) {

    /**
     * Copies a user inside the transaction that loaded it, while its roles can still be read.
     *
     * @param user the user
     * @return the profile
     */
    static Profile of(User user) {
      // skipcq: JAVA-W1035 a record with eight fields, not a class of static members
      return new Profile(
          user.getId(),
          user.getEmail(),
          user.getEmailVerifiedAt().isPresent(),
          user.getName(),
          user.getPhone().orElse(null),
          List.copyOf(user.getRoles()),
          user.seesPay(),
          user.getVersion());
    }
  }

  /**
   * Loads a user who may still sign in.
   *
   * @param userId the user
   * @return the user
   */
  private User activeUser(UUID userId) {
    return users
        .findByIdAndStatus(userId, UserStatus.ACTIVE)
        .orElseThrow(() ->
            new DomainException(
                IdentityErrorCode.INVALID_CREDENTIALS, "Sign in again to continue."));
  }
}
