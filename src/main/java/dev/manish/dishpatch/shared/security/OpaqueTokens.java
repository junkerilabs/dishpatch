package dev.manish.dishpatch.shared.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import org.springframework.security.crypto.keygen.Base64StringKeyGenerator;
import org.springframework.security.crypto.keygen.StringKeyGenerator;

/**
 * Random values handed to a client as refresh, password reset or other single-use tokens, and the
 * SHA-256 hash that is stored in their place. A value is 32 bytes from {@link
 * java.security.SecureRandom}, through Spring Security's key generator, in URL-safe Base64 without
 * padding.
 */
public final class OpaqueTokens {

  private static final int TOKEN_BYTES = 32;

  private static final StringKeyGenerator GENERATOR =
      new Base64StringKeyGenerator(Base64.getUrlEncoder().withoutPadding(), TOKEN_BYTES);

  /** Static helpers only. */
  private OpaqueTokens() {}

  /**
   * A new random token value.
   *
   * @return 43 URL-safe characters
   */
  public static String generate() {
    return GENERATOR.generateKey();
  }

  /**
   * The stored form of a token value.
   *
   * @param value the value the client holds
   * @return its SHA-256 hash as 64 lower-case hex digits
   */
  public static String hash(String value) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is required on every Java platform", e);
    }
  }
}
