package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.api.OperatorController.OperatorResponse;
import dev.manish.dishpatch.identity.application.OperatorInvitations;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorProfile;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.validation.PlainText;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Adding a platform operator by invitation (KAN-321). An administrator who just entered an
 * authenticator code invites them; the invited person chooses a password with the emailed link,
 * from an allowed network, before they have an account to sign in to.
 */
@RestController
public class OperatorInvitationController {

  private final OperatorInvitations invitations;

  OperatorInvitationController(OperatorInvitations invitations) {
    this.invitations = invitations;
  }

  /**
   * Adds an operator and emails them a link to choose their password.
   *
   * @param token the signed-in operator's token
   * @param request who, and which role
   * @return the new operator
   */
  @PostMapping(OperatorController.PATH)
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(
      operationId = "inviteOperator",
      summary = "Add an operator, who chooses a password through an emailed link")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      headers = @Header(name = HttpHeaders.LOCATION, description = "The new operator"),
      content = @Content(schema = @Schema(implementation = OperatorResponse.class)))
  @ApiResponse(
      responseCode = "409",
      description = "An operator with the email exists",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<OperatorResponse> invite(
      @AuthenticationPrincipal Jwt token, @Valid @RequestBody InviteOperatorRequest request) {
    Operator operator =
        invitations.invite(operatorId(token), request.email(), request.name(), request.role());
    return ResponseEntity.created(
            URI.create("%s/%s".formatted(OperatorController.PATH, operator.getId())))
        .body(
            OperatorResponse.of(
                new OperatorProfile(operator, operator.getCreatedAt(), false, false)));
  }

  /**
   * Emails another operator a link to choose a new password, and resets their authenticator when
   * asked. They are signed out everywhere and cannot sign in until they used the link.
   *
   * @param token the signed-in operator's token
   * @param operatorId the operator who starts over
   * @param request whether their authenticator is reset too
   * @return no content
   */
  @PostMapping(OperatorController.PATH + "/{operatorId}/sign-in-reset")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(
      operationId = "resetOperatorSignIn",
      summary = "Email another operator a link to choose a new password")
  @ApiResponse(responseCode = "204", description = "No Content")
  @ApiResponse(
      responseCode = "409",
      description = "The operator is disabled, or is the caller",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> resetSignIn(
      @AuthenticationPrincipal Jwt token,
      @PathVariable UUID operatorId,
      @Valid @RequestBody OperatorSignInResetRequest request) {
    invitations.resetSignIn(operatorId(token), operatorId, request.authenticatorToo());
    return ResponseEntity.noContent().build();
  }

  /**
   * Emails a new link to an operator who has not chosen a password yet.
   *
   * @param token the signed-in operator's token
   * @param operatorId the invited operator
   * @return no content
   */
  @PostMapping(OperatorController.PATH + "/{operatorId}/invitation")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(
      operationId = "resendOperatorInvitation",
      summary = "Email a new invitation link to an operator who has no password yet")
  @ApiResponse(responseCode = "204", description = "No Content")
  @ApiResponse(
      responseCode = "409",
      description = "The operator already chose a password",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> resend(
      @AuthenticationPrincipal Jwt token, @PathVariable UUID operatorId) {
    invitations.resend(operatorId(token), operatorId);
    return ResponseEntity.noContent().build();
  }

  /**
   * Sets a new operator's password with the token from their link. They then sign in and set up
   * their authenticator.
   *
   * @param request the token and the chosen password
   * @return no content
   */
  @PostMapping(OperatorSignInController.AUTH_PATH + "/invitation")
  @PermitAll
  @Operation(
      operationId = "acceptOperatorInvitation",
      summary = "Choose a new operator's password with the emailed link")
  @ApiResponse(responseCode = "204", description = "No Content")
  @RateLimitedResponse
  public ResponseEntity<Void> accept(@Valid @RequestBody AcceptOperatorInvitationRequest request) {
    invitations.accept(request.token(), request.password());
    return ResponseEntity.noContent().header(HttpHeaders.CACHE_CONTROL, "no-store").build();
  }

  private static UUID operatorId(Jwt token) {
    return UUID.fromString(token.getSubject());
  }

  /**
   * An operator to add.
   *
   * @param email the email they sign in with
   * @param name the name people read
   * @param role what they may do
   */
  public record InviteOperatorRequest(
      @NotBlank @Email @Size(max = 254) String email,
      @NotBlank @Size(max = 100) @Pattern(regexp = PlainText.ONE_LINE) String name,
      @NotNull OperatorRole role) {

    @Override
    public String toString() {
      return "InviteOperatorRequest[role=%s]".formatted(role);
    }
  }

  /**
   * A new operator's password.
   *
   * @param token the token from the link
   * @param password the chosen password
   */
  public record AcceptOperatorInvitationRequest(
      @NotBlank @Size(max = 200) String token, @NotBlank @Size(max = 200) String password) {

    @Override
    public String toString() {
      return "AcceptOperatorInvitationRequest[hidden]";
    }
  }

  /**
   * How an operator starts over.
   *
   * @param authenticatorToo true when they lost their authenticator app as well
   */
  public record OperatorSignInResetRequest(@NotNull Boolean authenticatorToo) {}
}
