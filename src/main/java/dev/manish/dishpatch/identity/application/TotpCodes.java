package dev.manish.dishpatch.identity.application;

import com.eatthepath.otp.TimeBasedOneTimePasswordGenerator;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import javax.imageio.ImageIO;
import org.apache.commons.codec.binary.Base32;

/**
 * Authenticator app codes (TOTP, RFC 6238) as every common authenticator app expects them: a
 * 160-bit secret, HMAC-SHA1, six digits and 30-second steps. The codes come from java-otp; this
 * class only adds the clock-drift window, the otpauth link and its QR code.
 */
final class TotpCodes {

  /** A code is accepted for the current step and one step either side, for clock drift. */
  private static final int DRIFT_STEPS = 1;

  private static final int SECRET_BYTES = 20;
  private static final int QR_SIZE = 240;
  private static final int BLACK = 0xFF000000;
  private static final int WHITE = 0xFFFFFFFF;

  private final TimeBasedOneTimePasswordGenerator generator =
      new TimeBasedOneTimePasswordGenerator();
  private final SecureRandom random = new SecureRandom();
  private final Base32 base32 = new Base32();
  private final String issuer;

  /**
   * Creates the codes.
   *
   * @param issuer the name an authenticator app shows above the code; a label only, so an entry
   *     added under an earlier name keeps working
   */
  TotpCodes(String issuer) {
    this.issuer = issuer;
  }

  /**
   * A new random shared secret.
   *
   * @return the secret's bytes
   */
  byte[] newSecret() {
    byte[] secret = new byte[SECRET_BYTES];
    random.nextBytes(secret);
    return secret;
  }

  /**
   * The secret as Base32 text without padding, the form people type into an authenticator app.
   *
   * @param secret the secret's bytes
   * @return the text
   */
  String encode(byte[] secret) {
    return base32.encodeToString(secret).replace("=", "");
  }

  /**
   * The bytes of a secret from its Base32 text.
   *
   * @param text the text {@link #encode} returned
   * @return the secret's bytes
   */
  byte[] decode(String text) {
    return base32.decode(text);
  }

  /**
   * Finds the step a code belongs to, within the drift window.
   *
   * @param secret the secret's bytes
   * @param code the code the operator typed, six digits
   * @param now the current time
   * @return the matching 30-second step, or empty when the code matches none
   */
  OptionalLong matchingStep(byte[] secret, String code, Instant now) {
    byte[] typed = code.getBytes(StandardCharsets.US_ASCII);
    SecretKey key = new SecretKeySpec(secret, generator.getAlgorithm());
    long stepSeconds = generator.getTimeStep().toSeconds();
    long current = now.getEpochSecond() / stepSeconds;
    OptionalLong match = OptionalLong.empty();
    // Every step in the window is checked, so the time taken does not show which one matched.
    for (long step = current - DRIFT_STEPS; step <= current + DRIFT_STEPS; step++) {
      byte[] expected =
          generate(key, Instant.ofEpochSecond(step * stepSeconds))
              .getBytes(StandardCharsets.US_ASCII);
      if (MessageDigest.isEqual(expected, typed)) {
        match = OptionalLong.of(step);
      }
    }
    return match;
  }

  /**
   * The code for a moment, as an authenticator app would show it.
   *
   * @param secret the secret's bytes
   * @param time the moment
   * @return the six-digit code
   */
  String codeAt(byte[] secret, Instant time) {
    return generate(new SecretKeySpec(secret, generator.getAlgorithm()), time);
  }

  /**
   * The otpauth link an authenticator app reads from the QR code.
   *
   * @param account the account name the app shows, the operator's email
   * @param secret the secret's bytes
   * @return the link
   */
  String otpauthUri(String account, byte[] secret) {
    return "otpauth://totp/%s?secret=%s&issuer=%s&algorithm=SHA1&digits=%d&period=%d"
        .formatted(
            encodeText("%s:%s".formatted(issuer, account)),
            encode(secret),
            encodeText(issuer),
            generator.getPasswordLength(),
            generator.getTimeStep().toSeconds());
  }

  private static String encodeText(String text) {
    return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
  }

  /**
   * The link as a QR code, a PNG image in a data URL that a web page can show directly.
   *
   * @param otpauthUri the link
   * @return the data URL
   */
  static String qrCode(String otpauthUri) {
    try {
      BitMatrix matrix =
          new QRCodeWriter()
              .encode(
                  otpauthUri,
                  BarcodeFormat.QR_CODE,
                  QR_SIZE,
                  QR_SIZE,
                  Map.of(EncodeHintType.MARGIN, 2));
      BufferedImage image =
          new BufferedImage(matrix.getWidth(), matrix.getHeight(), BufferedImage.TYPE_INT_RGB);
      for (int x = 0; x < matrix.getWidth(); x++) {
        for (int y = 0; y < matrix.getHeight(); y++) {
          image.setRGB(x, y, matrix.get(x, y) ? BLACK : WHITE);
        }
      }
      ByteArrayOutputStream png = new ByteArrayOutputStream();
      ImageIO.write(image, "png", png);
      return "data:image/png;base64,%s"
          .formatted(Base64.getEncoder().encodeToString(png.toByteArray()));
    } catch (WriterException e) {
      throw new IllegalStateException("The link does not fit in a QR code", e);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private String generate(SecretKey key, Instant time) {
    try {
      return generator.generateOneTimePasswordString(key, time, Locale.ROOT);
    } catch (InvalidKeyException e) {
      throw new IllegalStateException("A TOTP secret is always a valid HMAC key", e);
    }
  }
}
