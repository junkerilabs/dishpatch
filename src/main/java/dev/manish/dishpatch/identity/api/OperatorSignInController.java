package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.api.SignInController.LoginRequest;
import dev.manish.dishpatch.identity.api.SignInController.TokenResponse;
import dev.manish.dishpatch.identity.application.OperatorSignInService;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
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
   * Signs an operator in.
   *
   * @param request the email and password
   * @return the access token, with the refresh token in a cookie
   */
  @PostMapping("/login")
  @PermitAll
  @Operation(operationId = "signInOperator", summary = "Sign an operator in")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = TokenResponse.class)))
  @RateLimitedResponse
  public ResponseEntity<TokenResponse> login(@Valid @RequestBody LoginRequest request) {
    return SessionResponses.session(
        signIns.signIn(request.email(), request.password()), REFRESH_COOKIE_KEY, AUTH_PATH);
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
}
