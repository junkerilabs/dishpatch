package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A user, for owners and managers.
 *
 * @param id the user id
 * @param email the sign-in email; absent for an employee added with only a PIN, who signs in on the
 *     restaurant's tills alone
 * @param name the name people read
 * @param roles every role the user holds, lowest first
 * @param status whether they may sign in
 * @param emailVerified whether they proved they own the email; false for an invitation not yet
 *     accepted
 * @param invitedAt when they were invited, while they have not yet chosen a password
 * @param createdAt when the account was created
 * @param employeeNumber the number that payroll knows them by; absent for none
 */
public record AdminUserResponse(
    UUID id,
    String email,
    String name,
    List<Role> roles,
    UserStatus status,
    boolean emailVerified,
    Instant invitedAt,
    Instant createdAt,
    String employeeNumber) {

  static AdminUserResponse of(User user) {
    return new AdminUserResponse(
        user.getId(),
        user.findEmail().orElse(null),
        user.getName(),
        user.getRoles().stream().sorted().toList(),
        user.getStatus(),
        user.getEmailVerifiedAt().isPresent(),
        user.getInvitedAt().orElse(null),
        user.getCreatedAt(),
        user.getEmployeeNumber().orElse(null));
  }
}
