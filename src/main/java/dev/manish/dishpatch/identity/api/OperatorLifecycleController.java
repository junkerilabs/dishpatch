package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.api.OperatorSecondStepController.CodeRequest;
import dev.manish.dishpatch.identity.application.OperatorLifecycle;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Platform operator lifecycle controls (KAN-248) and recovery-code regeneration (KAN-247). Every
 * endpoint needs a fully signed-in operator; the security configuration requires both factors on
 * these routes. Acting on another operator needs an administrator who entered a code recently
 * (KAN-242), like resetting their authenticator, and actions that could take over or lock out an
 * account cannot be done to oneself.
 */
@RestController
public class OperatorLifecycleController {

  private final OperatorLifecycle lifecycle;

  OperatorLifecycleController(OperatorLifecycle lifecycle) {
    this.lifecycle = lifecycle;
  }

  /**
   * Issues a fresh set of recovery codes for the signed-in operator, invalidating the old set.
   *
   * @param token the signed-in operator's token
   * @param request a fresh authenticator code
   * @return the new recovery codes, shown only now
   */
  @PostMapping("/api/v1/platform/operators/me/recovery-codes")
  @PreAuthorize("hasRole('OPERATOR')")
  @Operation(
      operationId = "regenerateOperatorRecoveryCodes",
      summary = "Issue a fresh set of recovery codes for the signed-in operator")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = RecoveryCodesResponse.class)))
  @RateLimitedResponse
  public ResponseEntity<RecoveryCodesResponse> regenerateRecoveryCodes(
      @AuthenticationPrincipal Jwt token, @Valid @RequestBody CodeRequest request) {
    List<String> codes = lifecycle.regenerateRecoveryCodes(operatorId(token), request.code());
    return ResponseEntity.ok()
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(new RecoveryCodesResponse(codes));
  }

  /**
   * Changes the signed-in operator's password and ends every session.
   *
   * @param token the signed-in operator's token
   * @param request the current password, the new password and a fresh authenticator code
   * @return no content
   */
  @PostMapping("/api/v1/platform/operators/me/password")
  @PreAuthorize("hasRole('OPERATOR')")
  @Operation(
      operationId = "changeOperatorPassword",
      summary = "Change the signed-in operator's password")
  @ApiResponse(responseCode = "204", description = "No Content")
  @RateLimitedResponse
  public ResponseEntity<Void> changeOwnPassword(
      @AuthenticationPrincipal Jwt token,
      @Valid @RequestBody OperatorChangePasswordRequest request) {
    lifecycle.changeOwnPassword(
        operatorId(token), request.currentPassword(), request.newPassword(), request.code());
    return ResponseEntity.noContent().build();
  }

  /**
   * Resets another operator's password and ends their sessions; their authenticator is untouched.
   *
   * @param token the signed-in operator's token
   * @param operatorId the operator whose password is reset
   * @param request the new password
   * @return no content
   */
  @PostMapping("/api/v1/platform/operators/{operatorId}/password-reset")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(operationId = "resetOperatorPassword", summary = "Reset another operator's password")
  @ApiResponse(responseCode = "204", description = "No Content")
  public ResponseEntity<Void> resetPassword(
      @AuthenticationPrincipal Jwt token,
      @PathVariable UUID operatorId,
      @Valid @RequestBody OperatorPasswordResetRequest request) {
    lifecycle.resetPassword(operatorId(token), operatorId, request.newPassword());
    return ResponseEntity.noContent().build();
  }

  /**
   * Disables another operator and ends their sessions.
   *
   * @param token the signed-in operator's token
   * @param operatorId the operator to disable
   * @return no content
   */
  @PostMapping("/api/v1/platform/operators/{operatorId}/disable")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(operationId = "disableOperator", summary = "Disable another operator")
  @ApiResponse(responseCode = "204", description = "No Content")
  public ResponseEntity<Void> disable(
      @AuthenticationPrincipal Jwt token, @PathVariable UUID operatorId) {
    lifecycle.disable(operatorId(token), operatorId);
    return ResponseEntity.noContent().build();
  }

  /**
   * Re-enables a disabled operator.
   *
   * @param token the signed-in operator's token
   * @param operatorId the operator to enable
   * @return no content
   */
  @PostMapping("/api/v1/platform/operators/{operatorId}/enable")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(operationId = "enableOperator", summary = "Re-enable a disabled operator")
  @ApiResponse(responseCode = "204", description = "No Content")
  public ResponseEntity<Void> enable(
      @AuthenticationPrincipal Jwt token, @PathVariable UUID operatorId) {
    lifecycle.enable(operatorId(token), operatorId);
    return ResponseEntity.noContent().build();
  }

  /**
   * Ends every session of an operator.
   *
   * @param token the signed-in operator's token
   * @param operatorId whose sessions end
   * @return no content
   */
  @PostMapping("/api/v1/platform/operators/{operatorId}/revoke-sessions")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(operationId = "revokeOperatorSessions", summary = "End every session of an operator")
  @ApiResponse(responseCode = "204", description = "No Content")
  public ResponseEntity<Void> revokeSessions(
      @AuthenticationPrincipal Jwt token, @PathVariable UUID operatorId) {
    lifecycle.revokeSessions(operatorId(token), operatorId);
    return ResponseEntity.noContent().build();
  }

  /**
   * Unlocks another operator after too many wrong passwords or codes, without touching their
   * password or authenticator.
   *
   * @param token the signed-in operator's token
   * @param operatorId the locked operator
   * @return no content
   */
  @PostMapping("/api/v1/platform/operators/{operatorId}/unlock")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(operationId = "unlockOperator", summary = "Unlock another operator")
  @ApiResponse(responseCode = "204", description = "No Content")
  public ResponseEntity<Void> unlock(
      @AuthenticationPrincipal Jwt token, @PathVariable UUID operatorId) {
    lifecycle.unlock(operatorId(token), operatorId);
    return ResponseEntity.noContent().build();
  }

  private static UUID operatorId(Jwt token) {
    return UUID.fromString(token.getSubject());
  }

  /**
   * A fresh set of recovery codes.
   *
   * @param recoveryCodes the codes, shown only now
   */
  public record RecoveryCodesResponse(List<String> recoveryCodes) {

    @Override
    public String toString() {
      return "RecoveryCodesResponse[recoveryCodes=hidden]";
    }
  }

  /**
   * Changing one's own password.
   *
   * @param currentPassword the password now
   * @param newPassword the chosen password
   * @param code a fresh code from the authenticator app
   */
  public record OperatorChangePasswordRequest(
      @NotBlank @Size(max = 200) String currentPassword,
      @NotBlank @Size(max = 200) String newPassword,
      @NotBlank @Size(max = 20) String code) {

    @Override
    public String toString() {
      return "OperatorChangePasswordRequest[hidden]";
    }
  }

  /**
   * A password another operator chose for a reset.
   *
   * @param newPassword the chosen password
   */
  public record OperatorPasswordResetRequest(@NotBlank @Size(max = 200) String newPassword) {

    @Override
    public String toString() {
      return "OperatorPasswordResetRequest[hidden]";
    }
  }
}
