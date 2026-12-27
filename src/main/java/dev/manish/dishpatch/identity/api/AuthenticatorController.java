package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.application.AuthenticatorEnrolment;
import dev.manish.dishpatch.identity.application.SignInService;
import dev.manish.dishpatch.identity.application.SignInService.SecondFactorOn;
import dev.manish.dishpatch.identity.application.StaffAuthenticators;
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
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * An owner's or staff member's own authenticator app (KAN-182). The rule on each call lets in staff
 * whose token has no roles yet because they still have to set one up, and keeps customers out.
 */
@RestController
@RequestMapping(AuthenticatorController.PATH)
@PreAuthorize("isAuthenticated() and (hasRole('STAFF') or !hasRole('CUSTOMER'))")
public class AuthenticatorController {

  static final String PATH = "/api/v1/me/authenticator";

  private final StaffAuthenticators authenticators;
  private final SignInService signIns;

  AuthenticatorController(StaffAuthenticators authenticators, SignInService signIns) {
    this.authenticators = authenticators;
    this.signIns = signIns;
  }

  /**
   * Where the signed-in person stands with their second step.
   *
   * @param accessToken the caller's access token
   * @return whether it is on and required, and the recovery codes left
   */
  @GetMapping
  @Operation(operationId = "getAuthenticator", summary = "Read your authenticator app's status")
  public AuthenticatorStatus status(@AuthenticationPrincipal Jwt accessToken) {
    StaffAuthenticators.Status status = authenticators.status(userId(accessToken));
    return new AuthenticatorStatus(status.enabled(), status.required(), status.recoveryCodesLeft());
  }

  /**
   * Starts setting up an authenticator app, or starts over with a new secret.
   *
   * @param accessToken the caller's access token
   * @param request the current password
   * @return what to add to the app; it can be confirmed for ten minutes
   */
  @PostMapping
  @Operation(
      operationId = "startAuthenticatorSetup",
      summary = "Start setting up your authenticator app")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = AuthenticatorSetup.class)))
  @RateLimitedResponse
  public ResponseEntity<AuthenticatorSetup> start(
      @AuthenticationPrincipal Jwt accessToken, @Valid @RequestBody SetupRequest request) {
    AuthenticatorEnrolment enrolment =
        authenticators.start(userId(accessToken), request.currentPassword());
    return ResponseEntity.ok()
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(
            new AuthenticatorSetup(enrolment.secret(), enrolment.otpauthUri(), enrolment.qrCode()));
  }

  /**
   * Turns the second step on with the new app's first code. Every other session of the person ends;
   * this browser gets a new access token and refresh cookie.
   *
   * @param accessToken the caller's access token
   * @param request the code from the app
   * @return the new access token and the recovery codes, with the refresh token in a cookie
   */
  @PostMapping("/confirmation")
  @Operation(
      operationId = "confirmAuthenticatorSetup",
      summary = "Turn on your authenticator app with its first code")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = AuthenticatorConfirmed.class)))
  @RateLimitedResponse
  public ResponseEntity<AuthenticatorConfirmed> confirm(
      @AuthenticationPrincipal Jwt accessToken, @Valid @RequestBody AppCodeRequest request) {
    SecondFactorOn turnedOn = signIns.turnOnSecondFactor(userId(accessToken), request.code());
    var issued = turnedOn.signIn().accessToken();
    return SessionResponses.session(
        turnedOn.signIn(),
        SignInController.REFRESH_COOKIE,
        SignInController.AUTH_PATH,
        new AuthenticatorConfirmed(
            issued.value(), "Bearer", issued.expiresAt(), turnedOn.recoveryCodes()));
  }

  /**
   * Replaces the recovery codes; the old ones stop working.
   *
   * @param accessToken the caller's access token
   * @param request a code from the app
   * @return the new codes, shown only now
   */
  @PostMapping("/recovery-codes")
  @Operation(operationId = "replaceRecoveryCodes", summary = "Get new recovery codes")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = RecoveryCodeList.class)))
  @RateLimitedResponse
  public ResponseEntity<RecoveryCodeList> newRecoveryCodes(
      @AuthenticationPrincipal Jwt accessToken, @Valid @RequestBody AppCodeRequest request) {
    return ResponseEntity.ok()
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(
            new RecoveryCodeList(
                authenticators.newRecoveryCodes(userId(accessToken), request.code())));
  }

  /**
   * Turns the second step off, unless the restaurant requires it.
   *
   * @param accessToken the caller's access token
   * @param request a code from the app, or a recovery code
   * @return no content
   */
  @PostMapping("/removal")
  @Operation(operationId = "removeAuthenticator", summary = "Turn off your authenticator app")
  @ApiResponse(responseCode = "204", description = "No Content")
  @RateLimitedResponse
  public ResponseEntity<Void> remove(
      @AuthenticationPrincipal Jwt accessToken, @Valid @RequestBody SecondFactorRequest request) {
    authenticators.turnOff(userId(accessToken), request.code());
    return ResponseEntity.noContent().build();
  }

  private static UUID userId(Jwt accessToken) {
    return UUID.fromString(accessToken.getSubject());
  }

  /**
   * Where a person stands with their second step.
   *
   * @param enabled whether sign-in asks for a code
   * @param required whether the restaurant requires it from its staff
   * @param recoveryCodesLeft how many unused recovery codes are left
   */
  public record AuthenticatorStatus(boolean enabled, boolean required, int recoveryCodesLeft) {}

  /**
   * The start of a set-up.
   *
   * @param currentPassword the password the person signs in with
   */
  @Schema(name = "AuthenticatorSetupRequest")
  public record SetupRequest(@NotBlank @Size(max = 1000) String currentPassword) {

    @Override
    public String toString() {
      return "SetupRequest[]";
    }
  }

  /**
   * A code from an authenticator app.
   *
   * @param code six digits
   */
  @Schema(name = "AuthenticatorCodeRequest")
  public record AppCodeRequest(@NotBlank @Pattern(regexp = "\\d{6}") String code) {

    @Override
    public String toString() {
      return "AppCodeRequest[]";
    }
  }

  /**
   * A code from an authenticator app, or a recovery code.
   *
   * @param code the code, a recovery code with or without its dash
   */
  public record SecondFactorRequest(@NotBlank @Size(max = 20) String code) {

    @Override
    public String toString() {
      return "SecondFactorRequest[]";
    }
  }

  /**
   * What a person adds to an authenticator app.
   *
   * @param secret the shared secret in Base32, for typing in by hand
   * @param otpauthUri the otpauth link the QR code holds
   * @param qrCode the QR code, a PNG data URL
   */
  public record AuthenticatorSetup(String secret, String otpauthUri, String qrCode) {

    @Override
    public String toString() {
      return "AuthenticatorSetup[secret=hidden]";
    }
  }

  /**
   * A second step that was just turned on.
   *
   * @param accessToken the new access token
   * @param tokenType always {@code Bearer}
   * @param expiresAt when the access token stops working
   * @param recoveryCodes the recovery codes, shown only now
   */
  public record AuthenticatorConfirmed(
      String accessToken, String tokenType, Instant expiresAt, List<String> recoveryCodes) {

    @Override
    public String toString() {
      return "AuthenticatorConfirmed[expiresAt=%s]".formatted(expiresAt);
    }
  }

  /**
   * New recovery codes.
   *
   * @param recoveryCodes the codes, shown only now
   */
  public record RecoveryCodeList(List<String> recoveryCodes) {

    @Override
    public String toString() {
      return "RecoveryCodeList[]";
    }
  }
}
