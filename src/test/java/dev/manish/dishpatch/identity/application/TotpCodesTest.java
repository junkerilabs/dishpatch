package dev.manish.dishpatch.identity.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.support.TestData;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Authenticator app codes (KAN-199), checked against RFC 6238's own test vectors. */
class TotpCodesTest {

  /** RFC 6238 Appendix B's HMAC-SHA1 secret: the ASCII digits 1 to 0, twice. */
  private static final byte[] RFC_SECRET =
      "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

  private final TotpCodes totp = new TotpCodes("Coneeko");

  /**
   * The RFC lists eight-digit codes; a six-digit code is the same number's last six digits, as HOTP
   * truncation is a remainder (RFC 4226, section 5.3).
   */
  @ParameterizedTest(name = "at {0}s the code is {1}")
  @CsvSource({
    "59, 94287082",
    "1111111109, 07081804",
    "1111111111, 14050471",
    "1234567890, 89005924",
    "2000000000, 69279037",
    "20000000000, 65353130"
  })
  void codeAt_matchesTheRfcTestVectors(long seconds, String rfcCode) {
    assertThat(totp.codeAt(RFC_SECRET, Instant.ofEpochSecond(seconds)))
        .isEqualTo(rfcCode.substring(2));
  }

  @Test
  void matchingStep_acceptsTheCurrentStepAndOneEitherSide() {
    Instant now = Instant.ofEpochSecond(1_111_111_111L);
    long step = now.getEpochSecond() / 30;

    assertThat(totp.matchingStep(RFC_SECRET, "050471", now)).hasValue(step);
    assertThat(totp.matchingStep(RFC_SECRET, totp.codeAt(RFC_SECRET, now.minusSeconds(30)), now))
        .hasValue(step - 1);
    assertThat(totp.matchingStep(RFC_SECRET, totp.codeAt(RFC_SECRET, now.plusSeconds(30)), now))
        .hasValue(step + 1);
    assertThat(totp.matchingStep(RFC_SECRET, totp.codeAt(RFC_SECRET, now.minusSeconds(60)), now))
        .isEqualTo(OptionalLong.empty());
    assertThat(totp.matchingStep(RFC_SECRET, "000000", now)).isEmpty();
    assertThat(totp.matchingStep(RFC_SECRET, "50471", now)).isEmpty();
  }

  @Test
  void newSecret_is160RandomBitsThatSurviveBase32() {
    byte[] secret = totp.newSecret();

    assertThat(secret).hasSize(20).isNotEqualTo(totp.newSecret());
    String text = totp.encode(secret);
    assertThat(text).matches("[A-Z2-7]{32}");
    assertThat(totp.decode(text)).isEqualTo(secret);
  }

  @Test
  void otpauthUri_namesTheIssuerAccountAndParameters() {
    assertThat(totp.otpauthUri("ops+1@example.com", RFC_SECRET))
        .isEqualTo(
            """
            otpauth://totp/Coneeko%%3Aops%%2B1%%40example.com?secret=%s\
            &issuer=Coneeko&algorithm=SHA1&digits=6&period=30\
            """
                .formatted(totp.encode(RFC_SECRET)));
  }

  @Test
  void otpauthUri_encodesNameWithSpace() {
    assertThat(new TotpCodes("Two Words").otpauthUri("ops@example.com", RFC_SECRET))
        .startsWith("otpauth://totp/Two%20Words%3Aops%40example.com?")
        .contains("&issuer=Two%20Words&");
  }

  @Test
  void entryAddedUnderAnEarlierName_keepsWorking() {
    byte[] secret = totp.newSecret();
    String earlierLink = new TotpCodes("Dishpatch").otpauthUri(TestData.email(), secret);
    byte[] inTheApp = totp.decode(earlierLink.replaceFirst(".*[?&]secret=([A-Z2-7]+).*", "$1"));
    Instant now = Instant.now();

    assertThat(totp.matchingStep(secret, totp.codeAt(inTheApp, now), now)).isPresent();
  }

  @Test
  void qrCode_isPngDataUrl() {
    String qr = TotpCodes.qrCode(totp.otpauthUri(TestData.email(), RFC_SECRET));

    assertThat(qr).startsWith("data:image/png;base64,");
    byte[] png = Base64.getDecoder().decode(qr.substring("data:image/png;base64,".length()));
    assertThat(png).startsWith(0x89, 'P', 'N', 'G');
  }
}
