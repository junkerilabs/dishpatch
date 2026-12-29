package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.api.SignInController.LoginRequest;
import dev.manish.dishpatch.identity.api.SignInController.TokenResponse;
import dev.manish.dishpatch.identity.application.OperatorSignInService;
import dev.manish.dishpatch.identity.application.OperatorSignInService.NextStep;
import dev.manish.dishpatch.identity.application.OperatorSignInService.PasswordStep;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.security.RequiresTurnstile;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import java.time.Instant;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Platform operators sign in, refresh and sign out (KAN-155). The session cookie has its own name
 * and path, so a browser never sends an operator's refresh token to the tenant endpoints.
 */
@RestController
@RequestMapping(OperatorSignInController.AUTH_PATH)
public class OperatorSignInController {

  /** Where operators sign in. */
  public static final String AUTH_PATH = "/api/v1/platform/auth";

  /** The name of the operator refresh token cookie. */
  public static final String REFRESH_COOKIE_KEY = "operator_refresh_token";

  private final OperatorSignInService signIns;

  OperatorSignInController(OperatorSignInService signIns) {
    this.signIns = signIns;
  }

  /**
   * Sets the CSRF cookie the other operator sign-in calls need.
   *
   * @return no content
   */
  @GetMapping("/csrf")
  @PermitAll
  @Operation(
      operationId = "getOperatorCsrf",
      summary = "Set the CSRF cookie for the operator sign-in endpoints")
  @ApiResponse(responseCode = "204", description = "No Content")
  public ResponseEntity<Void> csrf() {
    return ResponseEntity.noContent().header(HttpHeaders.CACHE_CONTROL, "no-store").build();
  }

  /**
   * Checks an operator's password, the first of two sign-in steps (KAN-199). The token it returns
   * opens only the second step; the session starts when the second step passes.
   *
   * @param request the email and password
   * @return the second step's token and which second step comes next
   */
  @PostMapping("/login")
  @PermitAll
  @Operation(
      operationId = "signInOperator",
      summary = "Check an operator's password, the first of two sign-in steps")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = PasswordStepResponse.class)))
  @RateLimitedResponse
  @RequiresTurnstile(action = "operator-sign-in", value = RequiresTurnstile.When.OPERATOR_SIGN_IN)
  public ResponseEntity<PasswordStepResponse> login(@Valid @RequestBody LoginRequest request) {
    PasswordStep step = signIns.signIn(request.email(), request.password());
    return ResponseEntity.ok()
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(
            new PasswordStepResponse(
                step.accessToken().value(),
                "Bearer",
                step.accessToken().expiresAt(),
                step.nextStep()));
  }

  /**
   * Exchanges the refresh cookie for new tokens.
   *
   * @param refreshToken the cookie
   * @return the access token, with the next refresh token in a cookie
   */
  @PostMapping("/refresh")
  @PermitAll
  @Operation(
      operationId = "refreshOperatorSession",
      summary = "Get a new operator access token with the refresh cookie")
  public ResponseEntity<TokenResponse> refresh(
      @CookieValue(name = REFRESH_COOKIE_KEY, required = false) String refreshToken) {
    return SessionResponses.session(signIns.refresh(refreshToken), REFRESH_COOKIE_KEY, AUTH_PATH);
  }

  /**
   * Signs the operator out of this browser.
   *
   * @param refreshToken the cookie
   * @return no content, with the cookie cleared
   */
  @PostMapping("/logout")
  @PermitAll
  @Operation(operationId = "signOutOperator", summary = "Sign an operator out of this browser")
  @ApiResponse(responseCode = "204", description = "No Content")
  public ResponseEntity<Void> logout(
      @CookieValue(name = REFRESH_COOKIE_KEY, required = false) String refreshToken) {
    signIns.signOut(refreshToken);
    return SessionResponses.signedOut(REFRESH_COOKIE_KEY, AUTH_PATH);
  }

  /**
   * The answer to a right password: a token for the second step only.
   *
   * @param accessToken the token, accepted only by the second step's endpoints
   * @param tokenType always {@code Bearer}
   * @param expiresAt when the token stops working
   * @param nextStep set up an authenticator app, or enter its code
   */
  public record PasswordStepResponse(
      String accessToken, String tokenType, Instant expiresAt, NextStep nextStep) {

    @Override
    public String toString() {
      return "PasswordStepResponse[nextStep=%s]".formatted(nextStep);
    }
  }
}
