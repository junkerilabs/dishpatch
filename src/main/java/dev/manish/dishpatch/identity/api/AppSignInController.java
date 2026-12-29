package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.api.PasskeyController.PasskeyOptions;
import dev.manish.dishpatch.identity.api.PasskeyController.PasskeySignInRequest;
import dev.manish.dishpatch.identity.api.SignInController.LoginRequest;
import dev.manish.dishpatch.identity.application.Passkeys;
import dev.manish.dishpatch.identity.application.SessionKind;
import dev.manish.dishpatch.identity.application.SignInService;
import dev.manish.dishpatch.identity.application.SignInService.SignIn;
import dev.manish.dishpatch.identity.domain.IdentityErrorCode;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import dev.manish.dishpatch.shared.security.RequiresTurnstile;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Signing in from an app on a person's phone or tablet (KAN-364). The refresh token is in the
 * answer's body, for the device's secure storage, and comes back in the request's. No cookie is
 * read, so there is nothing for a forged request to ride on and no CSRF token is needed.
 *
 * <p>Browsers keep to {@link SignInController}, where no script can read the refresh token. Every
 * call here refuses one: a browser names the page a request comes from, and a script on that page
 * cannot leave the header out. The two kinds of refresh token don't work in each other's place.
 */
@RestController
@RequestMapping(AppSignInController.PATH)
public class AppSignInController {

  /** Browsers say with it where a request comes from, on every request over HTTPS. */
  private static final String FETCH_SITE = "Sec-Fetch-Site";

  static final String PATH = SignInController.AUTH_PATH + "/app";

  private final SignInService signIns;
  private final Passkeys passkeys;

  AppSignInController(SignInService signIns, Passkeys passkeys) {
    this.signIns = signIns;
    this.passkeys = passkeys;
  }

  /**
   * Refuses browsers, before any handler here runs.
   *
   * @param request the request
   * @throws DomainException with {@link IdentityErrorCode#APPS_ONLY}
   */
  @ModelAttribute
  void refuseBrowsers(HttpServletRequest request) {
    if (request.getHeader(HttpHeaders.ORIGIN) != null || request.getHeader(FETCH_SITE) != null) {
      throw new DomainException(
          IdentityErrorCode.APPS_ONLY, "Only an app signs in here. Use the website's sign-in.");
    }
  }

  /**
   * Signs in with a password. The bot check applies as it does on the website, so an app is no way
   * round it.
   *
   * @param request the email, the password and, when asked for, the authenticator code
   * @return the tokens
   */
  @PostMapping("/login")
  @PermitAll
  @Operation(
      operationId = "signInToApp",
      summary = "Sign in to an app with email and password",
      description =
          "For apps only: a request from a browser gets 403 APPS_ONLY. Keep refreshToken in the"
              + " device's secure storage. An account with an authenticator app answers 403"
              + " SECOND_FACTOR_REQUIRED; send the same request again with the code in code. After"
              + " several wrong passwords it answers 400 TURNSTILE_REQUIRED: show the bot check"
              + " from the restaurant's website in a web view and send its token.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = AppSessionResponse.class)))
  @RateLimitedResponse
  @RequiresTurnstile(action = "sign-in", value = RequiresTurnstile.When.AFTER_FAILED_SIGN_INS)
  public ResponseEntity<AppSessionResponse> login(@Valid @RequestBody LoginRequest request) {
    return session(
        signIns.signIn(request.email(), request.password(), request.code(), SessionKind.APP));
  }

  /**
   * Starts a sign-in with a passkey.
   *
   * @param request the restaurant's website, whose passkeys the app may use
   * @return the attempt, with the options for the device
   */
  @PostMapping("/passkey/options")
  @PermitAll
  @Operation(
      operationId = "startAppPasskeySignIn",
      summary = "Start signing in to an app with a passkey",
      description =
          "Give publicKey to the device's passkey service, then send its answer with the attempt's"
              + " id. The app has to be associated with the website. A website that is not set up"
              + " for passkeys gets 503 PASSKEYS_NOT_AVAILABLE.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = PasskeyOptions.class)))
  @RateLimitedResponse
  public ResponseEntity<PasskeyOptions> startPasskeySignIn(
      @Valid @RequestBody StartAppPasskeyRequest request) {
    return PasskeyController.options(passkeys.startSignIn(request.website()));
  }

  /**
   * Signs in with the device's answer.
   *
   * @param request the attempt and the answer
   * @return the tokens
   */
  @PostMapping("/passkey")
  @PermitAll
  @Operation(operationId = "signInToAppWithPasskey", summary = "Sign in to an app with a passkey")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = AppSessionResponse.class)))
  @RateLimitedResponse
  public ResponseEntity<AppSessionResponse> passkey(
      @Valid @RequestBody PasskeySignInRequest request) {
    return session(
        signIns.signInWithPasskey(request.attemptId(), request.credential(), SessionKind.APP));
  }

  /**
   * Exchanges the refresh token for new tokens.
   *
   * @param request the refresh token
   * @return the next tokens; the one sent stops working
   */
  @PostMapping("/refresh")
  @PermitAll
  @Operation(
      operationId = "refreshAppSession",
      summary = "Get an app new tokens with its refresh token",
      description =
          "Store the new refreshToken before using it: the old one works for a few seconds more,"
              + " and using it after that ends the session. 401 INVALID_REFRESH_TOKEN means the"
              + " person has to sign in again.")
  public ResponseEntity<AppSessionResponse> refresh(
      @Valid @RequestBody AppRefreshTokenRequest request) {
    return session(signIns.refresh(request.refreshToken(), SessionKind.APP));
  }

  /**
   * Signs the app out.
   *
   * @param request the refresh token
   * @return no content, also for a token that no longer works
   */
  @PostMapping("/logout")
  @PermitAll
  @Operation(operationId = "signOutOfApp", summary = "Sign out of an app")
  @ApiResponse(responseCode = "204", description = "No Content")
  public ResponseEntity<Void> logout(@Valid @RequestBody AppRefreshTokenRequest request) {
    signIns.signOut(request.refreshToken(), SessionKind.APP);
    return ResponseEntity.noContent().header(HttpHeaders.CACHE_CONTROL, "no-store").build();
  }

  private static ResponseEntity<AppSessionResponse> session(SignIn signIn) {
    return ResponseEntity.ok()
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(
            new AppSessionResponse(
                signIn.accessToken().value(),
                "Bearer",
                signIn.accessToken().expiresAt(),
                signIn.refreshToken().value(),
                signIn.refreshToken().expiresAt(),
                signIn.secondFactorSetupRequired()));
  }

  /**
   * The start of a passkey sign-in.
   *
   * @param website the restaurant's website, such as {@code https://shop.example.com}
   */
  public record StartAppPasskeyRequest(@NotBlank @Size(max = 300) String website) {}

  /**
   * An app's refresh token.
   *
   * @param refreshToken the token from the last sign-in or refresh
   */
  public record AppRefreshTokenRequest(@NotBlank @Size(max = 100) String refreshToken) {

    @Override
    public String toString() {
      return "AppRefreshTokenRequest[]";
    }
  }

  /**
   * An app's session.
   *
   * @param accessToken the bearer token for API calls
   * @param tokenType always {@code Bearer}
   * @param expiresAt when the access token expires
   * @param refreshToken gets the next tokens; works once
   * @param refreshExpiresAt when the person has to sign in again unless the app refreshes before
   * @param secondFactorSetupRequired whether the person must set up an authenticator app before the
   *     access token opens anything but their own account
   */
  public record AppSessionResponse(
      String accessToken,
      String tokenType,
      Instant expiresAt,
      String refreshToken,
      Instant refreshExpiresAt,
      boolean secondFactorSetupRequired) {

    @Override
    public String toString() {
      return "AppSessionResponse[expiresAt=%s]".formatted(expiresAt);
    }
  }
}
