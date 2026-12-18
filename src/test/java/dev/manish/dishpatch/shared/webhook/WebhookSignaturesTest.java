package dev.manish.dishpatch.shared.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import org.junit.jupiter.api.Test;

class WebhookSignaturesTest {

  /** RFC 4231 test case 1. */
  private static final byte[] RFC_KEY = filled(20, (byte) 0x0b);

  private static final byte[] RFC_DATA = "Hi There".getBytes(StandardCharsets.US_ASCII);
  private static final String RFC_MAC =
      "b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7";

  private static final byte[] SECRET = "whsec_test".getBytes(StandardCharsets.UTF_8);

  @Test
  void hmacSha256Hex_matchesTheRfcTestVector() {
    assertThat(WebhookSignatures.hmacSha256Hex(RFC_KEY, RFC_DATA)).isEqualTo(RFC_MAC);
  }

  @Test
  void hmacSha256Matches_acceptsTheSignatureInEitherCase() {
    assertThat(WebhookSignatures.hmacSha256Matches(RFC_KEY, RFC_DATA, RFC_MAC)).isTrue();
    assertThat(
            WebhookSignatures.hmacSha256Matches(
                RFC_KEY, RFC_DATA, RFC_MAC.toUpperCase(Locale.ROOT)))
        .isTrue();
  }

  @Test
  void hmacSha256Matches_failsWhenOneByteOfTheBodyDiffers() {
    byte[] sent = "{\"id\": \"evt_1\",  \"amount\": 1250}".getBytes(StandardCharsets.UTF_8);
    String signature = WebhookSignatures.hmacSha256Hex(SECRET, sent);
    byte[] reformatted = "{\"id\":\"evt_1\",\"amount\":1250}".getBytes(StandardCharsets.UTF_8);

    assertThat(WebhookSignatures.hmacSha256Matches(SECRET, sent, signature)).isTrue();
    assertThat(WebhookSignatures.hmacSha256Matches(SECRET, reformatted, signature)).isFalse();
  }

  @Test
  void hmacSha256Matches_failsForAnotherSecret() {
    String signature = WebhookSignatures.hmacSha256Hex(SECRET, RFC_DATA);

    assertThat(
            WebhookSignatures.hmacSha256Matches(
                "other".getBytes(StandardCharsets.UTF_8), RFC_DATA, signature))
        .isFalse();
  }

  @Test
  void hmacSha256Matches_failsForMissingOrMalformedSignatures() {
    assertThat(WebhookSignatures.hmacSha256Matches(RFC_KEY, RFC_DATA, null)).isFalse();
    assertThat(WebhookSignatures.hmacSha256Matches(RFC_KEY, RFC_DATA, "")).isFalse();
    assertThat(WebhookSignatures.hmacSha256Matches(RFC_KEY, RFC_DATA, "not hex")).isFalse();
    assertThat(WebhookSignatures.hmacSha256Matches(RFC_KEY, RFC_DATA, RFC_MAC.substring(1)))
        .isFalse();
    assertThat(WebhookSignatures.hmacSha256Matches(RFC_KEY, RFC_DATA, RFC_MAC.substring(0, 62)))
        .isFalse();
  }

  @Test
  void emptySecret_isRefused() {
    assertThatThrownBy(() -> WebhookSignatures.hmacSha256Hex(new byte[0], RFC_DATA))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("A webhook secret must not be empty");
  }

  private static byte[] filled(int length, byte value) {
    byte[] bytes = new byte[length];
    Arrays.fill(bytes, value);
    return bytes;
  }
}
