package dev.manish.dishpatch.identity.api;

import dev.manish.dishpatch.identity.api.SignInController.TokenResponse;
import dev.manish.dishpatch.identity.application.Passkeys;
import dev.manish.dishpatch.identity.application.Passkeys.Ceremony;
import dev.manish.dishpatch.identity.application.SessionKind;
import dev.manish.dishpatch.identity.application.SignInService;
import dev.manish.dishpatch.identity.domain.UserPasskey;
import dev.manish.dishpatch.shared.security.RateLimitedResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Passkeys (KAN-190): a signed-in person's own, and signing in with one. Adding and signing in each
 * take two calls, because the browser asks the device in between. Both read the {@code Origin}
 * header that browsers send by themselves, to know which website's passkeys are meant.
 */
@RestController
public class PasskeyController {

  static final String PATH = "/api/v1/me/passkeys";
  static final String SIGN_IN_PATH = SignInController.AUTH_PATH + "/passkey";

  private final Passkeys passkeys;
  private final SignInService signIns;

  PasskeyController(Passkeys passkeys, SignInService signIns) {
    this.passkeys = passkeys;
    this.signIns = signIns;
  }

  /**
   * The signed-in person's passkeys.
   *
   * @param accessToken the caller's access token
   * @return the passkeys, oldest first
   */
  @GetMapping(PATH)
  @PreAuthorize("isAuthenticated()")
  @Operation(operationId = "listPasskeys", summary = "List your passkeys")
  public List<PasskeyResponse> list(@AuthenticationPrincipal Jwt accessToken) {
    return passkeys.list(userId(accessToken)).stream().map(PasskeyResponse::of).toList();
  }

  /**
   * Starts adding a passkey.
   *
   * @param accessToken the caller's access token
   * @param origin the website the browser is on
   * @param request the current password, and a code when the person has an authenticator app
   * @return the attempt, with the options for {@code navigator.credentials.create}
   */
  @PostMapping(PATH + "/options")
  @PreAuthorize("isAuthenticated()")
  @Operation(
      operationId = "startAddingPasskey",
      summary = "Start adding a passkey",
      description =
          "Pass publicKey through PublicKeyCredential.parseCreationOptionsFromJSON to"
              + " navigator.credentials.create, then send the result's toJSON() with the attempt's"
              + " id. A person with an authenticator app also sends its code; without one they get"
              + " 403 SECOND_FACTOR_REQUIRED. A website that is not set up for passkeys gets 503"
              + " PASSKEYS_NOT_AVAILABLE.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = PasskeyOptions.class)))
  @RateLimitedResponse
  public ResponseEntity<PasskeyOptions> startAdding(
      @AuthenticationPrincipal Jwt accessToken,
      @RequestHeader(name = HttpHeaders.ORIGIN, required = false) String origin,
      @Valid @RequestBody StartPasskeyRequest request) {
    return options(
        passkeys.startAdding(
            userId(accessToken), request.currentPassword(), request.code(), origin));
  }

  /**
   * Adds the passkey the browser created.
   *
   * @param accessToken the caller's access token
   * @param request the attempt, a name and the browser's answer
   * @return the passkey
   */
  @PostMapping(PATH)
  @PreAuthorize("isAuthenticated()")
  @Operation(operationId = "addPasskey", summary = "Add the passkey the browser created")
  @ApiResponse(
      responseCode = "201",
      description = "Created",
      content = @Content(schema = @Schema(implementation = PasskeyResponse.class)))
  @RateLimitedResponse
  public ResponseEntity<PasskeyResponse> add(
      @AuthenticationPrincipal Jwt accessToken, @Valid @RequestBody AddPasskeyRequest request) {
    PasskeyResponse added =
        PasskeyResponse.of(
            passkeys.add(
                userId(accessToken), request.attemptId(), request.label(), request.credential()));
    return ResponseEntity.created(URI.create("%s/%s".formatted(PATH, added.id()))).body(added);
  }

  /**
   * Removes a passkey.
   *
   * @param accessToken the caller's access token
   * @param passkeyId the passkey
   * @return no content
   */
  @DeleteMapping(PATH + "/{passkeyId}")
  @PreAuthorize("isAuthenticated()")
  @Operation(operationId = "removePasskey", summary = "Remove a passkey")
  @ApiResponse(responseCode = "204", description = "No Content")
  public ResponseEntity<Void> remove(
      @AuthenticationPrincipal Jwt accessToken, @PathVariable UUID passkeyId) {
    passkeys.remove(userId(accessToken), passkeyId);
    return ResponseEntity.noContent().build();
  }

  /**
   * Starts a sign-in with a passkey. Needs the CSRF token, like the other sign-in calls.
   *
   * @param origin the website the browser is on
   * @return the attempt, with the options for {@code navigator.credentials.get}
   */
  @PostMapping(SIGN_IN_PATH + "/options")
  @PermitAll
  @Operation(
      operationId = "startPasskeySignIn",
      summary = "Start signing in with a passkey",
      description =
          "Pass publicKey through PublicKeyCredential.parseRequestOptionsFromJSON to"
              + " navigator.credentials.get, then send the result's toJSON() with the attempt's id."
              + " A website that is not set up for passkeys gets 503 PASSKEYS_NOT_AVAILABLE.")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = PasskeyOptions.class)))
  @RateLimitedResponse
  public ResponseEntity<PasskeyOptions> startSignIn(
      @RequestHeader(name = HttpHeaders.ORIGIN, required = false) String origin) {
    return options(passkeys.startSignIn(origin));
  }

  /**
   * Signs in with the browser's answer.
   *
   * @param request the attempt and the browser's answer
   * @return the access token, with the refresh token in a cookie
   */
  @PostMapping(SIGN_IN_PATH)
  @PermitAll
  @Operation(operationId = "signInWithPasskey", summary = "Sign in with a passkey")
  @ApiResponse(
      responseCode = "200",
      description = "OK",
      content = @Content(schema = @Schema(implementation = TokenResponse.class)))
  @RateLimitedResponse
  public ResponseEntity<TokenResponse> signIn(@Valid @RequestBody PasskeySignInRequest request) {
    return SessionResponses.session(
        signIns.signInWithPasskey(request.attemptId(), request.credential(), SessionKind.BROWSER),
        SignInController.REFRESH_COOKIE,
        SignInController.AUTH_PATH);
  }

  static ResponseEntity<PasskeyOptions> options(Ceremony ceremony) {
    return ResponseEntity.ok()
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(new PasskeyOptions(ceremony.id(), ceremony.publicKey()));
  }

  private static UUID userId(Jwt accessToken) {
    return UUID.fromString(accessToken.getSubject());
  }

  /**
   * One of the person's passkeys.
   *
   * @param id the passkey
   * @param label the name the person gave it
   * @param site the website host it works on
   * @param createdAt when it was added
   * @param lastUsedAt when the person last signed in with it, or absent
   */
  public record PasskeyResponse(
      UUID id, String label, String site, Instant createdAt, Instant lastUsedAt) {

    static PasskeyResponse of(UserPasskey passkey) {
      return new PasskeyResponse(
          passkey.getId(),
          passkey.getLabel(),
          passkey.getSite(),
          passkey.getCreatedAt(),
          passkey.getLastUsedAt().orElse(null));
    }
  }

  /**
   * A started attempt.
   *
   * @param attemptId sent back with the browser's answer; works once
   * @param publicKey the options for the browser, in WebAuthn's JSON form
   */
  public record PasskeyOptions(UUID attemptId, Map<String, Object> publicKey) {}

  /**
   * The start of adding a passkey.
   *
   * @param currentPassword the password the person signs in with
   * @param code a code from their authenticator app or a recovery code, when they have an app
   */
  public record StartPasskeyRequest(
      @NotBlank @Size(max = 1000) String currentPassword, @Size(max = 20) String code) {

    @Override
    public String toString() {
      return "StartPasskeyRequest[]";
    }
  }

  /**
   * A new passkey.
   *
   * @param attemptId the attempt it answers
   * @param label a name that tells the person which device it is
   * @param credential the browser's answer, in WebAuthn's JSON form
   */
  public record AddPasskeyRequest(
      @NotNull UUID attemptId,
      @NotBlank @Size(max = 100) String label,
      @NotEmpty Map<String, Object> credential) {}

  /**
   * A sign-in with a passkey.
   *
   * @param attemptId the attempt it answers
   * @param credential the browser's answer, in WebAuthn's JSON form
   */
  public record PasskeySignInRequest(
      @NotNull UUID attemptId, @NotEmpty Map<String, Object> credential) {}
}
