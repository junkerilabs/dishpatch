package dev.manish.dishpatch.shared.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.OctetSequenceKey;
import com.nimbusds.jose.jwk.RSAKey;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Turns the configured signing keys into Nimbus keys that name themselves by thumbprint. */
final class AccessTokenKeys {

  /** The algorithm a shared secret signs with. */
  static final JWSAlgorithm SECRET_ALGORITHM = JWSAlgorithm.HS256;

  /** The algorithm a private key signs with (KAN-183). */
  static final JWSAlgorithm PRIVATE_KEY_ALGORITHM = JWSAlgorithm.RS256;

  private static final int MIN_RSA_BITS = 2048;

  /** Holds only static helpers. */
  private AccessTokenKeys() {}

  /**
   * The keys of one audience: its private keys, newest first, then its secrets, newest first. The
   * first signs and all verify.
   *
   * @param properties the configured keys
   * @param audience the audience
   * @return one key per setting, each pinned to its algorithm, with its RFC 7638 thumbprint as id
   */
  static List<JWK> of(AccessTokenProperties properties, TokenAudience audience) {
    return Stream.concat(
            properties.privateKeys().of(audience).stream().map(AccessTokenKeys::rsaKey),
            properties.keys(audience).stream().map(AccessTokenKeys::secretKey))
        .toList();
  }

  /**
   * The only algorithms tokens may name when these keys verify them: HS256 while a secret is among
   * them, RS256 while a private key is. Each key also names its own, so a token can't have an RSA
   * public key used as an HMAC secret.
   *
   * @param keys an audience's keys
   * @return their algorithms
   */
  static Set<JWSAlgorithm> algorithms(List<JWK> keys) {
    return keys.stream()
        .map(key -> key instanceof RSAKey ? PRIVATE_KEY_ALGORITHM : SECRET_ALGORITHM)
        .collect(Collectors.toUnmodifiableSet());
  }

  /**
   * Builds the HMAC key for one secret.
   *
   * @param secret the configured secret, used as its UTF-8 bytes
   * @return the key, with its thumbprint as key id
   */
  private static JWK secretKey(String secret) {
    try {
      return new OctetSequenceKey.Builder(secret.getBytes(StandardCharsets.UTF_8))
          .algorithm(SECRET_ALGORITHM)
          .keyUse(KeyUse.SIGNATURE)
          .keyIDFromThumbprint()
          .build();
    } catch (JOSEException e) {
      throw new IllegalStateException("Cannot compute the access token key id", e);
    }
  }

  /**
   * Builds the RSA key pair for one private key. The public half comes from the private key's own
   * numbers, so it needs no setting.
   *
   * @param encoded Base64 of the private key's PKCS#8 DER form
   * @return the key pair, with its thumbprint as key id
   */
  private static JWK rsaKey(String encoded) {
    try {
      KeyFactory rsa = KeyFactory.getInstance("RSA");
      if (rsa.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(encoded.strip())))
              instanceof RSAPrivateCrtKey privateKey
          && privateKey.getModulus().bitLength() >= MIN_RSA_BITS) {
        RSAPublicKeySpec publicKey =
            new RSAPublicKeySpec(privateKey.getModulus(), privateKey.getPublicExponent());
        return new RSAKey.Builder((RSAPublicKey) rsa.generatePublic(publicKey))
            .privateKey(privateKey)
            .algorithm(PRIVATE_KEY_ALGORITHM)
            .keyUse(KeyUse.SIGNATURE)
            .keyIDFromThumbprint()
            .build();
      }
    } catch (GeneralSecurityException | IllegalArgumentException | JOSEException unreadable) {
      // Refused below. The cause is left out: a parser's message can quote the key.
    }
    throw new IllegalStateException(
        "An access token private key must be the Base64 of an RSA PKCS#8 DER key, %d bits up"
            .formatted(MIN_RSA_BITS));
  }
}
