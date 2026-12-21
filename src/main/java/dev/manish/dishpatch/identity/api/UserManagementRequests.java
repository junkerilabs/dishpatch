package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.UserStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Request bodies for staff user management. */
final class UserManagementRequests {

  private UserManagementRequests() {}

  /**
   * Invites a person to the staff.
   *
   * @param email their email address
   * @param name their name
   * @param role {@code STAFF}, {@code MANAGER} or {@code OWNER}, no higher than the caller's
   */
  @Schema(name = "InviteUserRequest")
  record InviteRequest(
      @NotBlank @Email @Size(max = 254) String email,
      @NotBlank @Size(max = 100) String name,
      @NotNull Role role) {}

  /**
   * A user's new staff role.
   *
   * @param role {@code STAFF}, {@code MANAGER} or {@code OWNER}, no higher than the caller's
   */
  @Schema(name = "ChangeUserRoleRequest")
  record RoleRequest(@NotNull Role role) {}

  /**
   * A user's new status.
   *
   * @param status {@code ACTIVE} to let them sign in, {@code DISABLED} to stop them
   */
  @Schema(name = "ChangeUserStatusRequest")
  record StatusRequest(@NotNull UserStatus status) {}
}
