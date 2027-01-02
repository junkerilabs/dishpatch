package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.api.StaffPinController.PinRequest;
import dev.manish.dishpatch.identity.api.UserManagementRequests.EmailRequest;
import dev.manish.dishpatch.identity.api.UserManagementRequests.EmployeeRequest;
import dev.manish.dishpatch.identity.api.UserManagementRequests.InviteRequest;
import dev.manish.dishpatch.identity.api.UserManagementRequests.NumberRequest;
import dev.manish.dishpatch.identity.api.UserManagementRequests.PayAccessRequest;
import dev.manish.dishpatch.identity.api.UserManagementRequests.RoleRequest;
import dev.manish.dishpatch.identity.api.UserManagementRequests.StatusRequest;
import dev.manish.dishpatch.identity.application.Employees;
import dev.manish.dishpatch.identity.application.PayAccessRules;
import dev.manish.dishpatch.identity.application.StaffManagement;
import dev.manish.dishpatch.identity.application.UserSearch;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Owners and managers manage the restaurant's users: staff and customers alike. Who may do what is
 * written in {@code docs/security/permissions.md}; the rules on roles (no role above your own, no
 * change to yourself, always one owner) are in {@link StaffManagement}.
 */
@RestController
@RequestMapping("/api/v1/admin/users")
@PreAuthorize("hasRole('MANAGER')")
public class UserManagementController {

  private static final SortAllowlist SORTABLE = SortAllowlist.of("name", "email", "createdAt");

  private final StaffManagement staff;
  private final Employees employees;
  private final PayAccessRules payAccess;

  /**
   * Creates the controller.
   *
   * @param staff the user management use cases
   * @param employees adds employees with a PIN
   * @param payAccess lets managers see what people earn
   */
  public UserManagementController(
      StaffManagement staff, Employees employees, PayAccessRules payAccess) {
    this.staff = staff;
    this.employees = employees;
    this.payAccess = payAccess;
  }

  /**
   * Lists the restaurant's users.
   *
   * @param accessToken the caller's access token
   * @param role only users with this role
   * @param status only users in this status
   * @param q only users whose name or email contains this text
   * @param invited only users whose invitation is pending, or only those without one
   * @param pageable the page; {@code name}, {@code email} or {@code createdAt} may be sorted on
   * @return a page of users
   */
  @GetMapping
  @Operation(operationId = "listUsers", summary = "List the restaurant's users")
  @ApiResponse(responseCode = "200", description = "OK")
  public PagedModel<AdminUserResponse> list(
      @AuthenticationPrincipal Jwt accessToken,
      @RequestParam(required = false) Role role,
      @RequestParam(required = false) UserStatus status,
      @Parameter(description = "Text in the name or email") @RequestParam(required = false)
          String q,
      @Parameter(description = "Only people whose invitation is pending, or only those without one")
          @RequestParam(required = false)
          Boolean invited,
      @ParameterObject @PageableDefault(size = 50, sort = "name") Pageable pageable) {
    return new PagedModel<>(
        staff
            .list(
                callerId(accessToken),
                new UserSearch(role, status, q, invited),
                SORTABLE.apply(pageable))
            .map(AdminUserResponse::of));
  }

  /**
   * Reads one user.
   *
   * @param accessToken the caller's access token
   * @param userId the user
   * @return the user
   */
  @GetMapping("/{userId}")
  @Operation(operationId = "getUser", summary = "Get a user")
  @ApiResponse(responseCode = "200", description = "OK")
  public AdminUserResponse get(
      @AuthenticationPrincipal Jwt accessToken, @PathVariable UUID userId) {
    return AdminUserResponse.of(staff.get(callerId(accessToken), userId));
  }

  /**
   * Invites a person to the staff. Their account starts with the role; the email lets them choose a
   * password.
   *
   * @param accessToken the caller's access token
   * @param request who and which role
   * @return the new user, with its {@code Location}
   */
  @PostMapping("/invitations")
  @Operation(
      operationId = "inviteUser",
      summary = "Invite a person to the staff",
      description =
          "A manager invites staff only. Inviting a manager or an owner takes an owner; anyone else"
              + " gets 403 ROLE_CHANGE_NOT_ALLOWED.")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = @Header(name = HttpHeaders.LOCATION, description = "The new user"),
      content = @Content(schema = @Schema(implementation = AdminUserResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "An account with the email exists",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @InvitationRateLimitedResponse
  public ResponseEntity<AdminUserResponse> invite(
      @AuthenticationPrincipal Jwt accessToken, @Valid @RequestBody InviteRequest request) {
    User user =
        staff.invite(callerId(accessToken), request.email(), request.name(), request.role());
    return ResponseEntity.created(URI.create("/api/v1/admin/users/%s".formatted(user.getId())))
        .body(AdminUserResponse.of(user));
  }

  /**
   * Adds an employee with a name and a PIN, and no email (KAN-495).
   *
   * @param accessToken the caller's access token
   * @param request who, their PIN and where they work
   * @return the new user, with its {@code Location}
   */
  @PostMapping
  @Operation(
      operationId = "addEmployee",
      summary = "Add an employee who has no email",
      description =
          "They work as staff on the location's paired tills with the PIN, and can't sign in"
              + " anywhere else until they are given an email. A manager adds people to their own"
              + " locations only.")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = @Header(name = HttpHeaders.LOCATION, description = "The new user"),
      content = @Content(schema = @Schema(implementation = AdminUserResponse.class)))
  @ApiResponse(
      responseCode = "422",
      description = "The PIN can't be used. Choose a different one",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public ResponseEntity<AdminUserResponse> addEmployee(
      @AuthenticationPrincipal Jwt accessToken, @Valid @RequestBody EmployeeRequest request) {
    User user =
        employees.add(callerId(accessToken), request.name(), request.pin(), request.locationId());
    return ResponseEntity.created(URI.create("/api/v1/admin/users/%s".formatted(user.getId())))
        .body(AdminUserResponse.of(user));
  }

  /**
   * Changes the PIN a person enters on the tills.
   *
   * @param accessToken the caller's access token
   * @param userId the person
   * @param request the new PIN
   * @return no content
   */
  @PutMapping("/{userId}/pin")
  @Operation(
      operationId = "changeUserPin",
      summary = "Change a person's PIN for the tills",
      description =
          "An owner changes a manager's or a staff member's; a manager, that of staff who work only"
              + " at the manager's locations. Nobody changes an owner's or their own here.")
  @ApiResponse(responseCode = "204", description = "The new PIN works; an earlier one doesn't")
  @ApiResponse(
      responseCode = "422",
      description = "The PIN can't be used. Choose a different one",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public ResponseEntity<Void> changePin(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID userId,
      @Valid @RequestBody PinRequest request) {
    employees.changePin(callerId(accessToken), userId, request.pin());
    return ResponseEntity.noContent().build();
  }

  /**
   * Sets or removes the number that payroll knows a person by (KAN-512).
   *
   * @param accessToken the caller's access token
   * @param userId the person
   * @param request the number
   * @return the user after the change
   */
  @PutMapping("/{userId}/employee-number")
  @Operation(
      operationId = "changeEmployeeNumber",
      summary = "Change the number that payroll knows a person by",
      description =
          "An owner changes everybody's; a manager, that of staff who work only at the manager's"
              + " locations. It can be a column of the time sheet's file.")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "409",
      description = "Somebody else has the number",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public AdminUserResponse changeEmployeeNumber(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID userId,
      @Valid @RequestBody NumberRequest request) {
    return AdminUserResponse.of(
        employees.changeNumber(callerId(accessToken), userId, request.numberOrNull()));
  }

  /**
   * Allows a manager to see and set what people earn, or ends it.
   *
   * @param accessToken an owner's token
   * @param userId the manager
   * @param request whether they may
   * @return 204 once it is saved
   */
  @PutMapping("/{userId}/pay-access")
  @PreAuthorize("hasRole('OWNER')")
  @Operation(
      operationId = "changePayAccess",
      summary = "Allow a manager to see and set what people earn, or end it",
      description =
          "Without it a manager sees hours only. It is for the manager's own locations, and ends"
              + " with the manager's role.")
  @ApiResponse(responseCode = "204", description = "Saved", content = @Content)
  @ApiResponse(
      responseCode = "409",
      description = "The person is no manager",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> changePayAccess(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID userId,
      @Valid @RequestBody PayAccessRequest request) {
    payAccess.allow(callerId(accessToken), userId, request.allowed());
    return ResponseEntity.noContent().build();
  }

  /**
   * Gives an employee without an email one, and sends them an invitation to choose a password.
   *
   * @param accessToken the caller's access token
   * @param userId the employee
   * @param request the email
   * @return the user after the change
   */
  @PutMapping("/{userId}/email")
  @Operation(
      operationId = "giveUserEmail",
      summary = "Give an employee without an email one",
      description = "They get an invitation to choose a password. Their PIN goes on working.")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "409",
      description = "The person has an email, or an account with this one exists",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @InvitationRateLimitedResponse
  public AdminUserResponse giveEmail(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID userId,
      @Valid @RequestBody EmailRequest request) {
    return AdminUserResponse.of(staff.giveEmail(callerId(accessToken), userId, request.email()));
  }

  /**
   * Changes a user's staff role. Their sessions end, so the new role applies at their next sign-in.
   *
   * @param accessToken the caller's access token
   * @param userId the user
   * @param request the new role
   * @return the user after the change
   */
  @PutMapping("/{userId}/role")
  @Operation(
      operationId = "changeUserRole",
      summary = "Change a user's staff role",
      description =
          "Only an owner makes someone a manager or an owner; anyone else gets 403"
              + " ROLE_CHANGE_NOT_ALLOWED.")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "409",
      description = "The change would leave the restaurant with no active owner",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public AdminUserResponse changeRole(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID userId,
      @Valid @RequestBody RoleRequest request) {
    return AdminUserResponse.of(staff.changeRole(callerId(accessToken), userId, request.role()));
  }

  /**
   * Disables or enables a user. Disabling ends their sessions and stops sign-in.
   *
   * @param accessToken the caller's access token
   * @param userId the user
   * @param request the new status
   * @return the user after the change
   */
  @PutMapping("/{userId}/status")
  @Operation(
      operationId = "changeUserStatus",
      summary = "Disable or enable a user",
      description =
          "A manager can disable another manager, but only an owner enables one again; a manager"
              + " who tries gets 403 ROLE_CHANGE_NOT_ALLOWED.")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "409",
      description = "The change would leave the restaurant with no active owner",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public AdminUserResponse changeStatus(
      @AuthenticationPrincipal Jwt accessToken,
      @PathVariable UUID userId,
      @Valid @RequestBody StatusRequest request) {
    return AdminUserResponse.of(
        staff.changeStatus(callerId(accessToken), userId, request.status()));
  }

  /**
   * Removes a person's authenticator app after they lost it (KAN-182). Their sessions end, and they
   * sign in with their password.
   *
   * @param accessToken the caller's access token
   * @param userId the person
   * @return no content
   */
  @DeleteMapping("/{userId}/authenticator")
  @Operation(
      operationId = "resetUserAuthenticator",
      summary = "Reset a person's authenticator app",
      description =
          "The same people may do this as may disable the person. Someone without an authenticator"
              + " app answers 409 SECOND_FACTOR_NOT_SET_UP.")
  @ApiResponse(responseCode = "204", description = "No Content")
  public ResponseEntity<Void> resetAuthenticator(
      @AuthenticationPrincipal Jwt accessToken, @PathVariable UUID userId) {
    staff.resetAuthenticator(callerId(accessToken), userId);
    return ResponseEntity.noContent().build();
  }

  private static UUID callerId(Jwt accessToken) {
    return UUID.fromString(accessToken.getSubject());
  }
}
