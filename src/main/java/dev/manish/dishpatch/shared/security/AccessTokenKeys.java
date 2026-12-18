package dev.manish.dishpatch.shared.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.OctetSequenceKey;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Turns the configured signing secrets into Nimbus keys that name themselves by thumbprint. */
final class AccessTokenKeys {

  /** The one algorithm access tokens are signed with; anything else is rejected. */
  static final JWSAlgorithm ALGORITHM = JWSAlgorithm.HS256;

  private AccessTokenKeys() {}

  /**
   * The keys of one audience, newest first.
   *
   * @param properties the configured secrets
   * @param audience the audience
   * @return one HMAC key per secret, each with its RFC 7638 thumbprint as key id
   */
  static List<JWK> of(AccessTokenProperties properties, TokenAudience audience) {
    return properties.keys(audience).stream().map(AccessTokenKeys::key).toList();
  }

  private static JWK key(String secret) {
    try {
      return new OctetSequenceKey.Builder(secret.getBytes(StandardCharsets.UTF_8))
          .algorithm(ALGORITHM)
          .keyUse(KeyUse.SIGNATURE)
          .keyIDFromThumbprint()
          .build();
    } catch (JOSEException e) {
      throw new IllegalStateException("Cannot compute the access token key id", e);
    }
  }
}
