package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.application.EmailChanges;
import dev.manish.dishpatch.identity.application.EmailVerifications;
import dev.manish.dishpatch.identity.application.PasswordResets;
import dev.manish.dishpatch.identity.application.SessionKind;
import dev.manish.dishpatch.identity.application.SignInService;
import dev.manish.dishpatch.identity.application.SignInService.SignIn;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.security.RequiresTurnstile;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Customer sign-up, sign-in, refresh and logout for the tenant the request names, and the links
 * that account emails carry.
 *
 * <p>Sign-in returns the access token in the body and sets the refresh token as an HttpOnly,
 * Secure, SameSite=Strict cookie that only the auth endpoints receive, so page scripts never see
 * it.
 */
@RestController
@RequestMapping(SignInController.AUTH_PATH)
public class SignInController {

  /** Where the auth endpoints live, and the only path the refresh cookie is sent to. */
  public static final String AUTH_PATH = "/api/v1/auth";

  /** The refresh token cookie. */
  public static final String REFRESH_COOKIE = "refresh_token";

  private final SignInService signIns;
  private final PasswordResets passwordResets;
  private final EmailChanges emailChanges;
  private final EmailVerifications emailVerifications;

  /**
   * The auth endpoints.
   *
   * @param signIns sign-up, sign-in, sessions and password change
   * @param passwordResets forgot and reset password
   * @param emailChanges confirms a new email address
   * @param emailVerifications confirms a new account's email address
   */
  SignInController(
      SignInService signIns,
      PasswordResets passwordResets,
      EmailChanges emailChanges,
      EmailVerifications emailVerifications) {
    this.signIns = signIns;
    this.passwordResets = passwordResets;
    this.emailChanges = emailChanges;
    this.emailVerifications = emailVerifications;
  }

  /**
   * Sets the {@code __Host-XSRF-TOKEN} cookie. Spring Security writes that cookie on any response
   * to a browser that lacks it; this endpoint gives a browser app one cheap call to make when it
   * starts. The app then copies the cookie into the {@code X-XSRF-TOKEN} header of every sign-up,
   * sign-in, refresh and logout.
   *
   * @return an empty 204
   */
  @GetMapping("/csrf")
  @PermitAll
  @Operation(summary = "Set the CSRF cookie for the sign-in endpoints")
  // Listing any response replaces the 200 springdoc infers, which this endpoint never sends.
  @ApiResponse(responseCode = "204", description = "No Content")
  public ResponseEntity<Void> csrf() {
    return ResponseEntity.noContent().header(HttpHeaders.CACHE_CONTROL, "no-store").build();
  }

  /**
   * Creates a customer account. Answers 202 whether or not the email already had an account.
   *
   * @param request the new account
   * @return an empty 202
   */
  @PostMapping("/register")
  @PermitAll
  @Operation(summary = "Create a customer account")
  // Listing any response replaces the one springdoc infers, so the success response is listed too.
  // 202 whether or not the email already has an account, so the answer reveals nothing.
  @ApiResponse(responseCode = "202", description = "Accepted")
  @RateLimitedResponse
  @RequiresTurnstile(action = "sign-up")
  public ResponseEntity<Void> register(@Valid @RequestBody RegisterRequest request) {
    signIns.register(request.email(), request.password(), request.name());
    return ResponseEntity.accepted().build();
  }

  /**
   * Signs in with email and password. An account with an authenticator app answers 403 {@code
   * SECOND_FACTOR_REQUIRED} until the request also has a code (KAN-182).
   *
   * @param request the credentials
   * @return the access token, with the refresh token in a cookie
   */
  @PostMapping("/login")
  @PermitAll
  @Operation(
      summary = "Sign in with email and password",
      description =
          "An account with an authenticator app answers 403 SECOND_FACTOR_REQUIRED; send the same"
              + " request again with the app's code, or a recovery code, in code. A wrong code"
              + " answers 422 INVALID_SECOND_FACTOR_CODE. A Turnstile token works once, so each"
              + " request needs a new one.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = TokenResponse.class)))
  @RateLimitedResponse
  @RequiresTurnstile(action = "sign-in", value = RequiresTurnstile.When.AFTER_FAILED_SIGN_INS)
  public ResponseEntity<TokenResponse> login(@Valid @RequestBody LoginRequest request) {
    return session(
        signIns.signIn(request.email(), request.password(), request.code(), SessionKind.BROWSER));
  }

  /**
   * Exchanges the refresh cookie for a new access token and a new refresh cookie. Needs the CSRF
   * token from {@link #csrf} in the {@code X-XSRF-TOKEN} header, because the browser sends the
   * cookie on its own.
   *
   * @param refreshToken the refresh cookie, if the browser sent one
   * @return the new access token, with the next refresh token in a cookie
   */
  @PostMapping("/refresh")
  @PermitAll
  @Operation(summary = "Get a new access token with the refresh cookie")
  public ResponseEntity<TokenResponse> refresh(
      @CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken) {
    return session(signIns.refresh(refreshToken, SessionKind.BROWSER));
  }

  /**
   * Ends this browser's session and clears the refresh cookie. Answers 204 even without a valid
   * cookie. Needs the CSRF token, like {@link #refresh}.
   *
   * @param refreshToken the refresh cookie, if the browser sent one
   * @return an empty 204 that clears the cookie
   */
  @PostMapping("/logout")
  @PermitAll
  @Operation(summary = "Sign out of this browser")
  // Listing any response replaces the 200 springdoc infers, which this endpoint never sends.
  @ApiResponse(responseCode = "204", description = "No Content")
  public ResponseEntity<Void> logout(
      @CookieValue(name = REFRESH_COOKIE, required = false) String refreshToken) {
    signIns.signOut(refreshToken, SessionKind.BROWSER);
    return signedOut();
  }

  /**
   * Ends every session of the signed-in user on every device and clears this browser's refresh
   * cookie.
   *
   * @param accessToken the caller's access token, whose subject is the user id
   * @return an empty 204 that clears the cookie
   */
  @PostMapping("/logout-all")
  @PreAuthorize("isAuthenticated()")
  @Operation(summary = "Sign out everywhere")
  // Listing any response replaces the 200 springdoc infers, which this endpoint never sends.
  @ApiResponse(responseCode = "204", description = "No Content")
  public ResponseEntity<Void> logoutEverywhere(@AuthenticationPrincipal Jwt accessToken) {
    signIns.signOutEverywhere(UUID.fromString(accessToken.getSubject()));
    return signedOut();
  }

  /**
   * Emails a password reset link when the email has an active account. Answers 202 in every case,
   * so the answer does not tell whether the email has an account.
   *
   * @param request the email
   * @return an empty 202
   */
  @PostMapping("/password/forgot")
  @PermitAll
  @Operation(summary = "Email a password reset link")
  @ApiResponse(responseCode = "202", description = "Accepted")
  @RateLimitedResponse
  @RequiresTurnstile(action = "password-forgot")
  public ResponseEntity<Void> forgotPassword(@Valid @RequestBody ForgotPasswordRequest request) {
    passwordResets.requestReset(request.email());
    return ResponseEntity.accepted().build();
  }

  /**
   * Sets a new password with the token from a reset link. Every session of the account ends; the
   * user signs in again with the new password.
   *
   * @param request the token and the new password
   * @return an empty 204
   */
  @PostMapping("/password/reset")
  @PermitAll
  @Operation(summary = "Choose a new password with a reset link")
  @ApiResponse(responseCode = "204", description = "No Content")
  @RateLimitedResponse
  public ResponseEntity<Void> resetPassword(@Valid @RequestBody ResetPasswordRequest request) {
    passwordResets.reset(request.token(), request.password());
    return ResponseEntity.noContent().header(HttpHeaders.CACHE_CONTROL, "no-store").build();
  }

  /**
   * Switches the sign-in email to the new address with the token from a confirmation link. Every
   * session of the account ends; the user signs in again with the new address. It needs no access
   * token, because the link may be opened on another device.
   *
   * @param request the token
   * @return an empty 204
   */
  @PostMapping("/email/confirm")
  @PermitAll
  @Operation(summary = "Confirm a new sign-in email with the link from the email")
  @ApiResponse(responseCode = "204", description = "No Content")
  @ApiResponse(
      responseCode = "422",
      description = "The link expired, was used, or can no longer change the email",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public ResponseEntity<Void> confirmEmail(@Valid @RequestBody ConfirmEmailRequest request) {
    emailChanges.confirm(request.token());
    return ResponseEntity.noContent().header(HttpHeaders.CACHE_CONTROL, "no-store").build();
  }

  /**
   * Confirms a new account's email address with the token from the verification link (KAN-241).
   * Ordering, saved addresses and loyalty need it. It needs no access token, because the link may
   * be opened on another device; the next refresh or sign-in carries the confirmed address.
   *
   * @param request the token
   * @return an empty 204
   */
  @PostMapping("/email/verify")
  @PermitAll
  @Operation(summary = "Confirm a new account's email with the link from the email")
  @ApiResponse(responseCode = "204", description = "No Content")
  @ApiResponse(
      responseCode = "422",
      description = "The link expired or was used",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  @RateLimitedResponse
  public ResponseEntity<Void> verifyEmail(@Valid @RequestBody ConfirmEmailRequest request) {
    emailVerifications.verify(request.token());
    return ResponseEntity.noContent().header(HttpHeaders.CACHE_CONTROL, "no-store").build();
  }

  /**
   * Changes the signed-in user's password. Every other session of the user ends; this browser gets
   * a new access token and refresh cookie.
   *
   * @param accessToken the caller's access token, whose subject is the user id
   * @param request the current and the new password
   * @return the new access token, with the new refresh token in a cookie
   */
  @PostMapping("/password/change")
  @PreAuthorize("isAuthenticated()")
  @Operation(summary = "Change the password and sign out other devices")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = TokenResponse.class)))
  @RateLimitedResponse
  public ResponseEntity<TokenResponse> changePassword(
      @AuthenticationPrincipal Jwt accessToken, @Valid @RequestBody ChangePasswordRequest request) {
    return session(
        signIns.changePassword(
            UUID.fromString(accessToken.getSubject()),
            request.currentPassword(),
            request.newPassword()));
  }

  /**
   * The answer to a sign-in or refresh: the access token in the body, the refresh token in the
   * cookie, and nothing cached.
   *
   * @param signIn the issued tokens
   * @return the response
   */
  private static ResponseEntity<TokenResponse> session(SignIn signIn) {
    return SessionResponses.session(signIn, REFRESH_COOKIE, AUTH_PATH);
  }

  /**
   * The answer to a logout: an empty 204 that tells the browser to drop the refresh cookie.
   *
   * @return the response
   */
  static ResponseEntity<Void> signedOut() {
    return SessionResponses.signedOut(REFRESH_COOKIE, AUTH_PATH);
  }

  /**
   * A new customer account.
   *
   * @param email the email to sign in with
   * @param password the chosen password; the password policy checks it
   * @param name the name people read
   */
  public record RegisterRequest(
      @NotBlank @Email @Size(max = 254) String email,
      @NotNull @Size(max = 1000) String password,
      @NotBlank @Size(max = 200) String name) {

    @Override
    public String toString() {
      return "RegisterRequest[email=" + email + "]";
    }
  }

  /**
   * Sign-in credentials.
   *
   * @param email the email
   * @param password the password
   * @param code the authenticator app's code or a recovery code, for an account that needs one
   */
  public record LoginRequest(
      @NotBlank @Size(max = 254) String email,
      @NotBlank @Size(max = 1000) String password,
      @Size(max = 20) String code) {

    @Override
    public String toString() {
      return "LoginRequest[email=" + email + "]";
    }
  }

  /**
   * A request for a password reset link.
   *
   * @param email the account's email
   */
  public record ForgotPasswordRequest(@NotBlank @Size(max = 254) String email) {

    @Override
    public String toString() {
      return "ForgotPasswordRequest[]";
    }
  }

  /**
   * A new password chosen with a reset link.
   *
   * @param token the token from the link
   * @param password the new password
   */
  public record ResetPasswordRequest(
      @NotBlank @Size(max = 100) String token, @NotNull @Size(max = 1000) String password) {

    @Override
    public String toString() {
      return "ResetPasswordRequest[]";
    }
  }

  /**
   * The token from an email confirmation link: an email change, or a new account's verification.
   *
   * @param token the token
   */
  public record ConfirmEmailRequest(@NotBlank @Size(max = 100) String token) {

    @Override
    public String toString() {
      return "ConfirmEmailRequest[]";
    }
  }

  /**
   * A password change by the signed-in user.
   *
   * @param currentPassword the password the user signs in with now
   * @param newPassword the new password
   */
  public record ChangePasswordRequest(
      @NotBlank @Size(max = 1000) String currentPassword,
      @NotNull @Size(max = 1000) String newPassword) {

    @Override
    public String toString() {
      return "ChangePasswordRequest[]";
    }
  }

  /**
   * A signed-in session's access token.
   *
   * @param accessToken the bearer token for API calls
   * @param tokenType always {@code Bearer}
   * @param expiresAt when the access token stops working
   * @param secondFactorSetupRequired true when the restaurant requires an authenticator app and
   *     this person has none: until they set one up at {@code /api/v1/me/authenticator}, the access
   *     token opens only their own account (KAN-182)
   */
  public record TokenResponse(
      String accessToken, String tokenType, Instant expiresAt, boolean secondFactorSetupRequired) {

    @Override
    public String toString() {
      return "TokenResponse[expiresAt=" + expiresAt + "]";
    }
  }
}
