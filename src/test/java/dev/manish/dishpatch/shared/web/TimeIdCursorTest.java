package dev.manish.dishpatch.shared.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class TimeIdCursorTest {

  @Test
  void decode_readsBackWhatEncodeWrote() {
    TimeIdCursor cursor =
        new TimeIdCursor(Instant.parse("2026-12-21T06:30:00.123456Z"), UUID.randomUUID());

    assertThat(TimeIdCursor.decode(cursor.encode())).contains(cursor);
  }

  @Test
  void encode_isUrlSafeWithoutPadding() {
    String text = new TimeIdCursor(Instant.EPOCH, UUID.randomUUID()).encode();

    assertThat(text).doesNotContain("+", "/", "=");
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" ", "not base64!", "bm90IGEgY3Vyc29y"})
  void decode_refusesTextItDidNotMake(String text) {
    assertThat(TimeIdCursor.decode(text)).isEmpty();
  }

  @Test
  void decode_refusesBadTimesAndIds() {
    assertThat(TimeIdCursor.decode(encoded("yesterday~%s".formatted(UUID.randomUUID())))).isEmpty();
    assertThat(TimeIdCursor.decode(encoded("%s~nope".formatted(Instant.EPOCH)))).isEmpty();
    assertThat(TimeIdCursor.decode(encoded("%s~%s~x".formatted(Instant.EPOCH, UUID.randomUUID()))))
        .isEmpty();
  }

  @Test
  void constructor_needsBothParts() {
    assertThatNullPointerException().isThrownBy(() -> new TimeIdCursor(null, UUID.randomUUID()));
    assertThatNullPointerException().isThrownBy(() -> new TimeIdCursor(Instant.EPOCH, null));
  }

  private static String encoded(String plain) {
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(plain.getBytes(StandardCharsets.UTF_8));
  }
}
