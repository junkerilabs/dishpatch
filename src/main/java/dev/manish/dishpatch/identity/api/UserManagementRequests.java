package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.shared.validation.PlainText;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/** Request bodies for staff user management. */
final class UserManagementRequests {

  private UserManagementRequests() {}

  /**
   * Invites a person to the staff.
   *
   * @param email their email address
   * @param name their name
   * @param role {@code STAFF}; from an owner, {@code MANAGER} or {@code OWNER} too
   */
  @Schema(name = "InviteUserRequest")
  record InviteRequest(
      @NotBlank @Email @Size(max = 254) String email,
      @NotBlank @Size(max = 100) String name,
      @NotNull Role role) {}

  /**
   * Adds an employee without an email.
   *
   * @param name their name
   * @param pin the four to six digits they enter on the restaurant's tills
   * @param locationId where they work
   */
  @Schema(name = "AddEmployeeRequest")
  record EmployeeRequest(
      @NotBlank @Size(max = 100) String name,
      @NotNull @Pattern(regexp = "[0-9]{4,6}") String pin,
      @NotNull UUID locationId) {

    @Override
    public String toString() {
      return "EmployeeRequest[locationId=%s]".formatted(locationId);
    }
  }

  /**
   * The email of an employee who had none.
   *
   * @param email their email address
   */
  @Schema(name = "GiveUserEmailRequest")
  record EmailRequest(@NotBlank @Email @Size(max = 254) String email) {}

  /**
   * The number that payroll knows a person by.
   *
   * @param employeeNumber the number, or absent to remove it
   */
  @Schema(name = "ChangeEmployeeNumberRequest")
  record NumberRequest(
      @Schema(description = "Absent to remove it", example = "1042")
          @Size(max = 32) @Pattern(regexp = PlainText.ONE_LINE) String employeeNumber) {

    /** An empty one is none. */
    String numberOrNull() {
      return employeeNumber == null || employeeNumber.isBlank() ? null : employeeNumber;
    }
  }

  /**
   * Whether a manager may see and set what people earn.
   *
   * @param allowed whether they may
   */
  @Schema(name = "ChangePayAccessRequest")
  record PayAccessRequest(@NotNull Boolean allowed) {}

  /**
   * A user's new staff role.
   *
   * @param role {@code STAFF}; from an owner, {@code MANAGER} or {@code OWNER} too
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
