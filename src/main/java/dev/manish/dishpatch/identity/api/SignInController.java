package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.application.SignInService;
import dev.manish.dishpatch.identity.application.SignInService.SignIn;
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
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.time.Instant;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Customer sign-up and sign-in for the tenant the request names.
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

  /**
   * The auth endpoints.
   *
   * @param signIns sign-up and sign-in
   */
  SignInController(SignInService signIns) {
    this.signIns = signIns;
  }

  /**
   * Sets the {@code XSRF-TOKEN} cookie. Spring Security writes that cookie on any response to a
   * browser that lacks it; this endpoint gives a browser app one cheap call to make when it starts.
   * The app then copies the cookie into the {@code X-XSRF-TOKEN} header of every sign-up, sign-in,
   * refresh and logout.
   *
   * @return an empty 204
   */
  @GetMapping("/csrf")
  @PermitAll
  @Operation(summary = "Set the CSRF cookie for the sign-in endpoints")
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
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "429",
      description = "Too many attempts from this address. Try again after Retry-After seconds.",
      headers = @Header(name = HttpHeaders.RETRY_AFTER, schema = @Schema(type = "integer")),
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<Void> register(@Valid @RequestBody RegisterRequest request) {
    signIns.register(request.email(), request.password(), request.name());
    return ResponseEntity.accepted().build();
  }

  /**
   * Signs in with email and password.
   *
   * @param request the credentials
   * @return the access token, with the refresh token in a cookie
   */
  @PostMapping("/login")
  @PermitAll
  @Operation(summary = "Sign in with email and password")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = TokenResponse.class)))
  @ApiResponse(
      responseCode = "429",
      description = "Too many attempts from this address. Try again after Retry-After seconds.",
      headers = @Header(name = HttpHeaders.RETRY_AFTER, schema = @Schema(type = "integer")),
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<TokenResponse> login(@Valid @RequestBody LoginRequest request) {
    SignIn signIn = signIns.signIn(request.email(), request.password());
    ResponseCookie cookie =
        ResponseCookie.from(REFRESH_COOKIE, signIn.refreshToken().value())
            .httpOnly(true)
            .secure(true)
            .sameSite("Strict")
            .path(AUTH_PATH)
            .maxAge(Duration.between(Instant.now(), signIn.refreshToken().expiresAt()))
            .build();
    return ResponseEntity.ok()
        .header(HttpHeaders.SET_COOKIE, cookie.toString())
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(
            new TokenResponse(
                signIn.accessToken().value(), "Bearer", signIn.accessToken().expiresAt()));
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
   */
  public record LoginRequest(
      @NotBlank @Size(max = 254) String email, @NotBlank @Size(max = 1000) String password) {

    @Override
    public String toString() {
      return "LoginRequest[email=" + email + "]";
    }
  }

  /**
   * A signed-in session's access token.
   *
   * @param accessToken the bearer token for API calls
   * @param tokenType always {@code Bearer}
   * @param expiresAt when the access token stops working
   */
  public record TokenResponse(String accessToken, String tokenType, Instant expiresAt) {

    @Override
    public String toString() {
      return "TokenResponse[expiresAt=" + expiresAt + "]";
    }
  }
}
