package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.api.SignInController.TokenResponse;
import dev.manish.dishpatch.identity.application.SignInService.SignIn;
import java.time.Duration;
import java.time.Instant;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;

/**
 * The answers that start and end a browser session: the access token in the body and the refresh
 * token in an HTTP-only, same-site cookie scoped to the sign-in endpoints. Shared by tenant users'
 * and operators' sign-in, each with its own cookie name and path.
 */
final class SessionResponses {

  private SessionResponses() {}

  /**
   * The answer to a sign-in or refresh.
   *
   * @param signIn the new tokens
   * @param cookie the refresh cookie's name
   * @param path the path the cookie is sent to
   * @return the response
   */
  static ResponseEntity<TokenResponse> session(SignIn signIn, String cookie, String path) {
    return session(
        signIn,
        cookie,
        path,
        new TokenResponse(
            signIn.accessToken().value(),
            "Bearer",
            signIn.accessToken().expiresAt(),
            signIn.secondFactorSetupRequired()));
  }

  /**
   * The answer that starts a session with a body of its own, such as an operator's new recovery
   * codes alongside the access token.
   *
   * @param signIn the new tokens
   * @param cookie the refresh cookie's name
   * @param path the path the cookie is sent to
   * @param body the response body
   * @param <T> the body's type
   * @return the response
   */
  static <T> ResponseEntity<T> session(SignIn signIn, String cookie, String path, T body) {
    Duration maxAge = Duration.between(Instant.now(), signIn.refreshToken().expiresAt());
    return ResponseEntity.ok()
        .header(
            HttpHeaders.SET_COOKIE,
            refreshCookie(cookie, path, signIn.refreshToken().value(), maxAge).toString())
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(body);
  }

  /**
   * The answer to a sign-out: the refresh cookie is cleared.
   *
   * @param cookie the refresh cookie's name
   * @param path the path the cookie is sent to
   * @return the response
   */
  static ResponseEntity<Void> signedOut(String cookie, String path) {
    return ResponseEntity.noContent()
        .header(HttpHeaders.SET_COOKIE, refreshCookie(cookie, path, "", Duration.ZERO).toString())
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .build();
  }

  private static ResponseCookie refreshCookie(
      String name, String path, String value, Duration maxAge) {
    return ResponseCookie.from(name, value)
        .httpOnly(true)
        .secure(true)
        .sameSite("Strict")
        .path(path)
        .maxAge(maxAge)
        .build();
  }
}
