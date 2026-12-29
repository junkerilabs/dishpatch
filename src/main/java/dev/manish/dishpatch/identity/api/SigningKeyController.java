package dev.manish.dishpatch.identity.api;

import com.nimbusds.jose.jwk.RSAKey;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.shared.web.ProblemSchema;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.annotation.security.PermitAll;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * The public keys that verify access tokens, as a JSON Web Key Set (RFC 7517), so another service
 * can check a token without holding a secret (KAN-183). Each audience has its own set, as each has
 * its own keys: a service that takes staff tokens never trusts a customer key. The path names no
 * tenant and sits outside {@code /api}, where key-set readers send no {@code X-Tenant} header.
 */
@RestController
@PermitAll
public class SigningKeyController {

  /** How long a reader may keep the keys. A new key is published before it signs anything. */
  private static final CacheControl CACHE =
      CacheControl.maxAge(Duration.ofMinutes(5)).cachePublic();

  private final AccessTokenIssuer accessTokens;

  /**
   * Creates the controller.
   *
   * @param accessTokens knows the public keys
   */
  public SigningKeyController(AccessTokenIssuer accessTokens) {
    this.accessTokens = accessTokens;
  }

  /**
   * An audience's public keys, newest first.
   *
   * @param audience the audience, as the token's {@code aud} claim names it
   * @return the key set, empty while that audience signs with a shared secret
   */
  @GetMapping("/.well-known/jwks/{audience}")
  @Operation(
      operationId = "getSigningKeys",
      summary = "Get the public keys that verify one audience's access tokens",
      description =
          "A JSON Web Key Set. It is empty while that audience's tokens are signed with a shared"
              + " secret. Tokens name their key in the kid header.")
  @ApiResponse(responseCode = "200", description = "OK")
  @ApiResponse(
      responseCode = "404",
      description = "No such audience",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_PROBLEM_JSON_VALUE,
              schema = @Schema(implementation = ProblemSchema.class)))
  public ResponseEntity<JwkSetResponse> getSigningKeys(
      @Schema(allowableValues = {"customer", "staff", "operator", "operator-access", "device"})
          @PathVariable
          String audience) {
    TokenAudience named =
        Arrays.stream(TokenAudience.values())
            .filter(candidate -> candidate.claimValue().equals(audience))
            .findFirst()
            .orElseThrow(() ->
                new DomainException(PlatformErrorCode.NOT_FOUND, "There is no such audience."));
    return ResponseEntity.ok()
        .cacheControl(CACHE)
        .body(
            new JwkSetResponse(
                accessTokens.publicKeys(named).stream().map(JwkResponse::of).toList()));
  }

  /**
   * A JSON Web Key Set.
   *
   * @param keys the public keys, newest first
   */
  public record JwkSetResponse(
      @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<JwkResponse> keys) {}

  /**
   * One RSA public key, with the names RFC 7517 and RFC 7518 give its parts.
   *
   * @param kty the key type
   * @param use what the key is for
   * @param alg the only algorithm it verifies
   * @param kid the key id tokens name
   * @param n the modulus, Base64url
   * @param e the exponent, Base64url
   */
  public record JwkResponse(
      @Schema(example = "RSA") String kty,
      @Schema(example = "sig") String use,
      @Schema(example = "RS256") String alg,
      @Schema(example = "Hq7bXyk2jzVdJ0cQm8nW1rTfLs5uAeGp9iBoZtRxE3M") String kid,
      String n,
      @Schema(example = "AQAB") String e) {

    static JwkResponse of(RSAKey key) {
      return new JwkResponse(
          key.getKeyType().getValue(),
          key.getKeyUse().identifier(),
          key.getAlgorithm().getName(),
          key.getKeyID(),
          key.getModulus().toString(),
          key.getPublicExponent().toString());
    }
  }
}
