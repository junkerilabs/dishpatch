package dev.manish.dishpatch.shared.webhook;

import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;

/**
 * Checks HMAC-SHA256 webhook signatures.
 *
 * <p>The signed content is whatever the sender signs, built from the raw body exactly as received:
 * the body alone, or for example a timestamp, a dot and the body. Comparison takes the same time
 * whether or not the signatures match, so a caller cannot learn a valid signature byte by byte.
 */
public final class WebhookSignatures {

  /** The JCA name of the algorithm. */
  private static final String ALGORITHM = "HmacSHA256";

  private WebhookSignatures() {}

  /**
   * Signs content with a shared secret.
   *
   * @param secret the secret shared with the sender
   * @param signedContent the bytes the sender signs
   * @return the signature as lowercase hex
   */
  public static String hmacSha256Hex(byte[] secret, byte[] signedContent) {
    return HexFormat.of().formatHex(hmacSha256(secret, signedContent));
  }

  /**
   * Whether a signature the sender supplied matches the content.
   *
   * @param secret the secret shared with the sender
   * @param signedContent the bytes the sender signs
   * @param signatureHex the signature from the request, as hex in either case
   * @return {@code true} only if the signature is well-formed hex and matches
   */
  public static boolean hmacSha256Matches(
      byte[] secret, byte[] signedContent, @Nullable String signatureHex) {
    if (signatureHex == null) {
      return false;
    }
    byte[] supplied;
    try {
      supplied = HexFormat.of().parseHex(signatureHex);
    } catch (IllegalArgumentException notHex) {
      return false;
    }
    return MessageDigest.isEqual(hmacSha256(secret, signedContent), supplied);
  }

  /**
   * Computes the HMAC.
   *
   * @param secret the shared secret; must not be empty
   * @param signedContent the signed bytes
   * @return the raw HMAC
   * @throws IllegalArgumentException if the secret is empty
   */
  private static byte[] hmacSha256(byte[] secret, byte[] signedContent) {
    if (secret.length == 0) {
      throw new IllegalArgumentException("A webhook secret must not be empty");
    }
    try {
      Mac mac = Mac.getInstance(ALGORITHM);
      mac.init(new SecretKeySpec(secret, ALGORITHM));
      return mac.doFinal(signedContent);
    } catch (NoSuchAlgorithmException | InvalidKeyException unavailable) {
      // Every Java runtime must provide HmacSHA256, and any non-empty key is valid for it.
      throw new IllegalStateException("HMAC-SHA256 is not available", unavailable);
    }
  }
}
