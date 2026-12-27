package dev.manish.dishpatch.delivery.infrastructure;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import dev.manish.dishpatch.location.IntegrationCredentials;
import dev.manish.dishpatch.location.IntegrationProvider.Fields;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;

/**
 * Signs the short-lived token each DoorDash request carries, with the location's own access key: an
 * HS256 JWT whose header names DoorDash's token version.
 */
final class DoorDashTokens {

  /** How long a token works; DoorDash's own examples use five minutes. */
  static final Duration LIFETIME = Duration.ofMinutes(5);

  private static final String VERSION_HEADER = "dd-ver";
  private static final String VERSION = "DD-JWT-V1";
  private static final String KEY_ID_CLAIM = "kid";
  private static final String AUDIENCE = "doordash";

  private final Clock clock;

  DoorDashTokens(Clock clock) {
    this.clock = clock;
  }

  /**
   * The {@code Authorization} header for one request.
   *
   * @param credentials the location's DoorDash access key
   * @return the header's value
   * @throws IllegalStateException if the saved key cannot sign, which the check on saving rules out
   */
  String authorization(IntegrationCredentials credentials) {
    Instant now = clock.instant();
    SignedJWT token =
        new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.HS256)
                .type(JOSEObjectType.JWT)
                .customParam(VERSION_HEADER, VERSION)
                .build(),
            new JWTClaimsSet.Builder()
                .audience(AUDIENCE)
                .issuer(credentials.setting(Fields.DEVELOPER_ID))
                .claim(KEY_ID_CLAIM, credentials.setting(Fields.KEY_ID))
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plus(LIFETIME)))
                .build());
    try {
      token.sign(
          new MACSigner(
              Base64.getUrlDecoder().decode(credentials.secret(Fields.SIGNING_SECRET_FIELD))));
    } catch (JOSEException | IllegalArgumentException unusable) {
      throw new IllegalStateException("The saved DoorDash signing secret cannot sign", unusable);
    }
    return "Bearer %s".formatted(token.serialize());
  }
}
