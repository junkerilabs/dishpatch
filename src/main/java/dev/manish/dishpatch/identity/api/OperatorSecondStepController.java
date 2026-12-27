package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.api.SignInController.TokenResponse;
import dev.manish.dishpatch.identity.application.OperatorSignInService;
import dev.manish.dishpatch.identity.application.OperatorSignInService.ConfirmedSignIn;
import dev.manish.dishpatch.identity.application.OperatorSignInService.EnrolmentStep;
import dev.manish.dishpatch.identity.application.OperatorSignInService.RecoveredSignIn;
import dev.manish.dishpatch.identity.application.SignInService.SignIn;
import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.IssuedAccessToken;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Platform operators' second sign-in step (KAN-199): setting up an authenticator app, entering its
 * code or a recovery code, and one operator resetting another's authenticator. The step's own
 * endpoints take the token from the password step; the security configuration requires both factors
 * everywhere else on the platform routes.
 */
@RestController
public class OperatorSecondStepController {

  /** Where the second step lives, under the operators' sign-in path. */
  public static final String SECOND_STEP_PATH = OperatorSignInController.AUTH_PATH + "/totp";

  private final OperatorSignInService signIns;

  OperatorSecondStepController(OperatorSignInService signIns) {
    this.signIns = signIns;
  }

  /**
   * Starts setting up an authenticator app, or starts over with a new secret.
   *
   * @param token the password step's token
   * @return the secret, its otpauth link and the link as a QR code
   */
  @PostMapping(SECOND_STEP_PATH + "/enrolment")
  @PreAuthorize("isAuthenticated() and !hasRole('OPERATOR')")
  @Operation(
      operationId = "startOperatorAuthenticatorSetup",
      summary = "Start setting up an operator's authenticator app")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_JSON_VALUE,
              schema = @Schema(implementation = EnrolmentResponse.class)))
  @RateLimitedResponse
  public ResponseEntity<EnrolmentResponse> startEnrolment(@AuthenticationPrincipal Jwt token) {
    EnrolmentStep started = signIns.startEnrolment(operatorId(token), stepId(token));
    var enrolment = started.enrolment();
    return ResponseEntity.ok()
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(
            new EnrolmentResponse(
                enrolment.secret(),
                enrolment.otpauthUri(),
                enrolment.qrCode(),
                started.accessToken().value(),
                started.accessToken().expiresAt()));
  }

  /**
   * Confirms the new authenticator with its first code and starts the session.
   *
   * @param token the password step's token
   * @param request the code from the app
   * @return the access token and the recovery codes, with the refresh token in a cookie
   */
  @PostMapping(SECOND_STEP_PATH + "/enrolment/confirm")
  @PreAuthorize("isAuthenticated() and !hasRole('OPERATOR')")
  @Operation(
      operationId = "confirmOperatorAuthenticatorSetup",
      summary = "Confirm an operator's new authenticator app and finish signing in")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = ConfirmedResponse.class)))
  @RateLimitedResponse
  public ResponseEntity<ConfirmedResponse> confirmEnrolment(
      @AuthenticationPrincipal Jwt token, @Valid @RequestBody CodeRequest request) {
    ConfirmedSignIn confirmed =
        signIns.confirmEnrolment(operatorId(token), stepId(token), request.code());
    SignIn signIn = confirmed.signIn();
    return session(
        signIn,
        new ConfirmedResponse(
            signIn.accessToken().value(),
            "Bearer",
            signIn.accessToken().expiresAt(),
            confirmed.recoveryCodes()));
  }

  /**
   * Checks the authenticator code and starts the session.
   *
   * @param token the password step's token
   * @param request the code from the app
   * @return the access token, with the refresh token in a cookie
   */
  @PostMapping(SECOND_STEP_PATH + "/verify")
  @PreAuthorize("isAuthenticated() and !hasRole('OPERATOR')")
  @Operation(
      operationId = "verifyOperatorCode",
      summary = "Check an operator's authenticator code and finish signing in")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = TokenResponse.class)))
  @RateLimitedResponse
  public ResponseEntity<TokenResponse> verify(
      @AuthenticationPrincipal Jwt token, @Valid @RequestBody CodeRequest request) {
    return SessionResponses.session(
        signIns.verify(operatorId(token), stepId(token), request.code()),
        OperatorSignInController.REFRESH_COOKIE_KEY,
        OperatorSignInController.AUTH_PATH);
  }

  /**
   * Checks a fresh authenticator code from a signed-in operator, which sensitive platform actions
   * such as inviting an owner need within the last few minutes (KAN-242). The session and its
   * refresh cookie stay as they are.
   *
   * @param token the signed-in operator's token
   * @param request the code from the app
   * @return an access token that shows the code was just entered
   */
  @PostMapping(SECOND_STEP_PATH + "/step-up")
  @PreAuthorize("hasRole('OPERATOR')")
  @Operation(
      operationId = "stepUpOperator",
      summary = "Enter a fresh authenticator code before a sensitive platform action")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = TokenResponse.class)))
  @RateLimitedResponse
  public TokenResponse stepUp(
      @AuthenticationPrincipal Jwt token, @Valid @RequestBody CodeRequest request) {
    IssuedAccessToken stepped = signIns.stepUp(operatorId(token), request.code());
    return new TokenResponse(stepped.value(), "Bearer", stepped.expiresAt(), false);
  }

  /**
   * Uses a recovery code in place of the authenticator and starts the session.
   *
   * @param token the password step's token
   * @param request one of the operator's recovery codes
   * @return the access token and how many recovery codes are left, with the refresh cookie
   */
  @PostMapping(SECOND_STEP_PATH + "/recovery")
  @PreAuthorize("isAuthenticated() and !hasRole('OPERATOR')")
  @Operation(
      operationId = "recoverOperatorSignIn",
      summary = "Finish an operator's sign-in with a recovery code")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = RecoveredResponse.class)))
  @RateLimitedResponse
  public ResponseEntity<RecoveredResponse> recover(
      @AuthenticationPrincipal Jwt token, @Valid @RequestBody RecoveryCodeRequest request) {
    RecoveredSignIn recovered = signIns.recover(operatorId(token), stepId(token), request.code());
    SignIn signIn = recovered.signIn();
    return session(
        signIn,
        new RecoveredResponse(
            signIn.accessToken().value(),
            "Bearer",
            signIn.accessToken().expiresAt(),
            recovered.recoveryCodesLeft()));
  }

  /**
   * Resets another operator's authenticator and ends their sessions; they set up a new one at their
   * next sign-in. Operators cannot reset their own.
   *
   * @param token the signed-in operator's token
   * @param operatorId the operator whose authenticator is reset
   * @return no content
   */
  @DeleteMapping("/api/v1/platform/operators/{operatorId}/totp")
  @PreAuthorize("hasRole('OPERATOR_ADMIN')")
  @Operation(
      operationId = "resetOperatorAuthenticator",
      summary = "Reset another operator's authenticator app")
  @ApiResponse(responseCode = "204", description = "No Content")
  public ResponseEntity<Void> reset(
      @AuthenticationPrincipal Jwt token, @PathVariable UUID operatorId) {
    signIns.resetSecondStep(operatorId(token), operatorId);
    return ResponseEntity.noContent().build();
  }

  private static <T> ResponseEntity<T> session(SignIn signIn, T body) {
    return SessionResponses.session(
        signIn,
        OperatorSignInController.REFRESH_COOKIE_KEY,
        OperatorSignInController.AUTH_PATH,
        body);
  }

  private static UUID operatorId(Jwt token) {
    return UUID.fromString(token.getSubject());
  }

  /**
   * The sign-in attempt a password-step token belongs to, from its {@code jti} claim (KAN-245). A
   * token without one was not issued for a second step and is refused like a spent one.
   */
  private static UUID stepId(Jwt token) {
    try {
      return UUID.fromString(token.getId());
    } catch (RuntimeException e) {
      throw new DomainException(
          IdentityErrorCode.INVALID_CREDENTIALS, "Sign in again to continue.");
    }
  }

  /**
   * A code from an authenticator app.
   *
   * @param code six digits
   */
  public record CodeRequest(@NotBlank @Pattern(regexp = "\\d{6}") String code) {

    @Override
    public String toString() {
      return "CodeRequest[code=hidden]";
    }
  }

  /**
   * A recovery code, with or without its dash.
   *
   * @param code the code
   */
  public record RecoveryCodeRequest(@NotBlank @Size(max = 20) String code) {

    @Override
    public String toString() {
      return "RecoveryCodeRequest[code=hidden]";
    }
  }

  /**
   * What an operator adds to an authenticator app.
   *
   * @param secret the shared secret in Base32, for typing in by hand
   * @param otpauthUri the otpauth link the QR code holds
   * @param qrCode the QR code, a PNG data URL
   * @param accessToken the fresh password-step token for the confirmation; the presented token was
   *     spent starting enrolment (KAN-245)
   * @param accessTokenExpiresAt when that token stops working
   */
  public record EnrolmentResponse(
      String secret,
      String otpauthUri,
      String qrCode,
      String accessToken,
      Instant accessTokenExpiresAt) {

    @Override
    public String toString() {
      return "EnrolmentResponse[secret=hidden]";
    }
  }

  /**
   * A finished sign-in with a new authenticator.
   *
   * @param accessToken the access token
   * @param tokenType always {@code Bearer}
   * @param expiresAt when the access token stops working
   * @param recoveryCodes the recovery codes, shown only now
   */
  public record ConfirmedResponse(
      String accessToken, String tokenType, Instant expiresAt, List<String> recoveryCodes) {

    @Override
    public String toString() {
      return "ConfirmedResponse[expiresAt=%s]".formatted(expiresAt);
    }
  }

  /**
   * A finished sign-in with a recovery code.
   *
   * @param accessToken the access token
   * @param tokenType always {@code Bearer}
   * @param expiresAt when the access token stops working
   * @param recoveryCodesLeft how many unused recovery codes remain
   */
  public record RecoveredResponse(
      String accessToken, String tokenType, Instant expiresAt, int recoveryCodesLeft) {

    @Override
    public String toString() {
      return "RecoveredResponse[expiresAt=%s]".formatted(expiresAt);
    }
  }
}
