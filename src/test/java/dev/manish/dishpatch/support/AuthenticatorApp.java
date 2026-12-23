package dev.manish.dishpatch.support;

import com.eatthepath.otp.TimeBasedOneTimePasswordGenerator;
import java.security.InvalidKeyException;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import javax.crypto.spec.SecretKeySpec;
import org.apache.commons.codec.binary.Base32;

/**
 * Plays an operator's authenticator app in tests (KAN-199): the code for a shared secret at a given
 * moment. Each accepted code moves the operator's last used step forward, so a test that signs in
 * more than once takes each code from a later step.
 */
public final class AuthenticatorApp {

  /** The step the server uses too: the library's default, as {@code TotpCodes} reads it. */
  private static final Duration STEP = new TimeBasedOneTimePasswordGenerator().getTimeStep();

  private final byte[] secret;
  private int nextStep;

  /**
   * An app with a secret added.
   *
   * @param base32Secret the secret as the enrolment returned it
   */
  public AuthenticatorApp(String base32Secret) {
    this.secret = new Base32().decode(base32Secret);
  }

  /**
   * The code the server accepts next: the current step's first, then each next step's, staying
   * within the one-step drift the server allows only for the first two.
   *
   * @return six digits
   */
  public String nextCode() {
    return codeAt(Instant.now().plus(STEP.multipliedBy(nextStep++)));
  }

  /**
   * The step a moment falls in, as the server stores it for the last code used.
   *
   * @param time the moment
   * @return the step number since the epoch
   */
  public static long stepAt(Instant time) {
    return time.getEpochSecond() / STEP.toSeconds();
  }

  /**
   * The code for a moment.
   *
   * @param time the moment
   * @return six digits
   */
  public String codeAt(Instant time) {
    TimeBasedOneTimePasswordGenerator generator = new TimeBasedOneTimePasswordGenerator();
    try {
      return generator.generateOneTimePasswordString(
          new SecretKeySpec(secret, generator.getAlgorithm()), time, Locale.ROOT);
    } catch (InvalidKeyException e) {
      throw new IllegalStateException(e);
    }
  }
}
