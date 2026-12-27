package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.api.UserManagementRequests.InviteRequest;
import dev.manish.dishpatch.identity.api.UserManagementRequests.RoleRequest;
import dev.manish.dishpatch.identity.application.StaffManagement;
import dev.manish.dishpatch.identity.application.UserSearch;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.shared.tenancy.TenantDirectory;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import dev.manish.dishpatch.shared.web.SortAllowlist;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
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
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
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
 * Platform operators help a tenant with its people (KAN-157): invite its first owner or staff,
 * resend or withdraw an invitation, and change roles with the owners' guard rails. Each call runs
 * in the chosen tenant's context with the tenant admins' use cases, so the changes land in the
 * tenant's own audit log marked as an operator's.
 */
@RestController
@RequestMapping(PlatformMemberController.PATH)
@PreAuthorize("hasRole('OPERATOR')")
public class PlatformMemberController {

  static final String PATH = "/api/v1/platform/tenants/{tenantId}/members";

  private static final SortAllowlist SORTABLE = SortAllowlist.of("name", "email", "createdAt");

  private final StaffManagement staff;
  private final TenantDirectory tenants;

  PlatformMemberController(StaffManagement staff, TenantDirectory tenants) {
    this.staff = staff;
    this.tenants = tenants;
  }

  /**
   * Pages a tenant's people.
   *
   * @param tenantId the tenant
   * @param role only people holding this role
   * @param status only people in this status
   * @param q text in the name or email
   * @param invited only people whose invitation is pending, or only those without one
   * @param pageable the page and order
   * @return one page of people
   */
  @GetMapping
  @Operation(operationId = "listTenantMembers", summary = "List a tenant's people")
  public PagedModel<AdminUserResponse> listTenantMembers(
      @PathVariable UUID tenantId,
      @RequestParam(required = false) Role role,
      @RequestParam(required = false) UserStatus status,
      @Parameter(description = "Text in the name or email") @RequestParam(required = false)
          String q,
      @Parameter(description = "Only people whose invitation is pending, or only those without one")
          @RequestParam(required = false)
          Boolean invited,
      @ParameterObject @PageableDefault(size = 50, sort = "name") Pageable pageable) {
    return tenants.within(
        tenantId,
        () ->
            new PagedModel<>(
                staff
                    .listForPlatform(
                        new UserSearch(role, status, q, invited), SORTABLE.apply(pageable))
                    .map(AdminUserResponse::of)));
  }

  /**
   * Invites a person to a tenant's staff, owner included.
   *
   * @param tenantId the tenant
   * @param request who and which role
   * @return the invited person
   */
  @PostMapping("/invitations")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(operationId = "inviteTenantMember", summary = "Invite a person to a tenant")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      content = @Content(schema = @Schema(implementation = AdminUserResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "An account with the email exists",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @InvitationRateLimitedResponse
  public ResponseEntity<AdminUserResponse> inviteTenantMember(
      @PathVariable UUID tenantId, @Valid @RequestBody InviteRequest request) {
    AdminUserResponse invited =
        tenants.within(
            tenantId,
            () ->
                AdminUserResponse.of(
                    staff.inviteForPlatform(request.email(), request.name(), request.role())));
    return ResponseEntity.created(
            URI.create(
                "%s/%s".formatted(PATH.replace("{tenantId}", tenantId.toString()), invited.id())))
        .body(invited);
  }

  /**
   * Sends a pending invitation again with a new link.
   *
   * @param tenantId the tenant
   * @param userId the invited person
   * @return the person
   */
  @PostMapping("/{userId}/invitation")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(operationId = "resendTenantInvitation", summary = "Send an invitation again")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = AdminUserResponse.class)))
  @InvitationNotPendingResponse
  @InvitationRateLimitedResponse
  public AdminUserResponse resendTenantInvitation(
      @PathVariable UUID tenantId, @PathVariable UUID userId) {
    return tenants.within(tenantId, () -> AdminUserResponse.of(staff.resendInvitation(userId)));
  }

  /**
   * Withdraws a pending invitation.
   *
   * @param tenantId the tenant
   * @param userId the invited person
   * @return no content
   */
  @DeleteMapping("/{userId}/invitation")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(operationId = "revokeTenantInvitation", summary = "Withdraw an invitation")
  @ApiResponse(responseCode = "204", description = "No Content")
  @InvitationNotPendingResponse
  public ResponseEntity<Void> revokeTenantInvitation(
      @PathVariable UUID tenantId, @PathVariable UUID userId) {
    tenants.within(
        tenantId,
        () -> {
          staff.revokeInvitation(userId);
          return null;
        });
    return ResponseEntity.noContent().build();
  }

  /**
   * Removes a person's authenticator app, for a restaurant whose only owner lost theirs (KAN-182).
   * Check who is asking first: this leaves the password as the only sign-in step.
   *
   * @param tenantId the tenant
   * @param userId the person
   * @return no content
   */
  @DeleteMapping("/{userId}/authenticator")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(
      operationId = "resetTenantMemberAuthenticator",
      summary = "Reset a person's authenticator app")
  @ApiResponse(responseCode = "204", description = "No Content")
  public ResponseEntity<Void> resetTenantMemberAuthenticator(
      @PathVariable UUID tenantId, @PathVariable UUID userId) {
    tenants.within(
        tenantId,
        () -> {
          staff.resetAuthenticatorForPlatform(userId);
          return null;
        });
    return ResponseEntity.noContent().build();
  }

  /**
   * Changes a person's staff role; the tenant keeps an active owner.
   *
   * @param tenantId the tenant
   * @param userId the person
   * @param request the new role
   * @return the person
   */
  @PutMapping("/{userId}/role")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(operationId = "changeTenantMemberRole", summary = "Change a person's role")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = AdminUserResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "The tenant would have no active owner",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public AdminUserResponse changeTenantMemberRole(
      @PathVariable UUID tenantId,
      @PathVariable UUID userId,
      @Valid @RequestBody RoleRequest request) {
    return tenants.within(
        tenantId, () -> AdminUserResponse.of(staff.changeRoleForPlatform(userId, request.role())));
  }

  /** Documents the 409 for an invitation that is no longer pending. */
  @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
  @java.lang.annotation.Target(java.lang.annotation.ElementType.METHOD)
  @ApiResponse(
      responseCode = "409",
      description = "The person already chose a password",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @interface InvitationNotPendingResponse {}
}
