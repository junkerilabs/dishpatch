package dev.manish.dishpatch.shared.security;

import com.nimbusds.jose.jwk.JWK;
import java.time.Clock;
import java.util.List;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtAudienceValidator;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.JwtTypeValidator;

/**
 * Verifies the tokens that {@link AccessTokenIssuer#issueForProgram} signs (KAN-396). They name the
 * plain issuer and one address, so a token of a customer, of staff or of an operator never passes
 * here, as these never pass there.
 */
public final class ProgramAccessDecoder {

  /** Static access only. */
  private ProgramAccessDecoder() {}

  /**
   * A verifier for one address.
   *
   * @param properties the issuer and signing keys
   * @param resource the address
   * @param clock the clock expiry is checked against
   * @return a decoder that accepts only programs' tokens for that address
   */
  public static JwtDecoder forResource(
      AccessTokenProperties properties, String resource, Clock clock) {
    List<JWK> keys = AccessTokenKeys.of(properties, TokenAudience.STAFF);
    JwtTimestampValidator timestamps = new JwtTimestampValidator();
    timestamps.setClock(clock);
    timestamps.setAllowEmptyExpiryClaim(false);
    return AccessTokenConfiguration.decoder(
        keys,
        new DelegatingOAuth2TokenValidator<>(
            List.of(
                new JwtTypeValidator(AccessTokenIssuer.JWT_TYPE),
                timestamps,
                new JwtIssuerValidator(properties.issuer()),
                new JwtAudienceValidator(resource),
                new JwtClaimValidator<>(JwtClaimNames.SUB, AccessTokenConfiguration::isUuid),
                new JwtClaimValidator<>(
                    AccessTokenIssuer.TENANT_CLAIM, AccessTokenConfiguration::isUuid),
                new JwtClaimValidator<>(
                    AccessTokenIssuer.ACCESS_SESSION_CLAIM, AccessTokenConfiguration::isUuid),
                new JwtClaimValidator<Object>(
                    AccessTokenIssuer.CLIENT_CLAIM, String.class::isInstance))));
  }
}
