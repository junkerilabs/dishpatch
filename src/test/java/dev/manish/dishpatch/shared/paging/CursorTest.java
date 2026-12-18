package dev.manish.dishpatch.shared.paging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CursorTest {

  @Test
  void encode_thenDecode_returnsSameValues() {
    Cursor cursor = Cursor.of("2026-12-18T10:00:00.000Z", "0193b7a2-1c4e-7b1a-9f00-000000000001");

    assertThat(Cursor.decode(cursor.encode())).isEqualTo(cursor);
  }

  @Test
  void encode_valuesWithSeparatorsAndUnicode_roundTrip() {
    Cursor cursor = Cursor.of("a,b;c|d", "", "Café ☕");

    assertThat(Cursor.decode(cursor.encode()).values()).containsExactly("a,b;c|d", "", "Café ☕");
  }

  @Test
  void encode_isUrlSafeWithoutPadding() {
    String encoded = Cursor.of("??>>", "~~~").encode();

    assertThat(encoded).matches("[A-Za-z0-9_-]+");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "not a cursor", "AA", "AgE", "!!!!"})
  void decode_garbage_isRejected(String encoded) {
    assertThatThrownBy(() -> Cursor.decode(encoded))
        .isInstanceOfSatisfying(
            InvalidPageRequestException.class, e -> assertThat(e.parameter()).isEqualTo("cursor"));
  }

  @Test
  void decode_unknownVersion_isRejected() {
    String encoded =
        Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[] {9, 1, 0, 0});

    assertThatThrownBy(() -> Cursor.decode(encoded))
        .isInstanceOf(InvalidPageRequestException.class);
  }

  @Test
  void decode_trailingBytes_isRejected() {
    String valid = Cursor.of("x").encode();
    byte[] bytes = Base64.getUrlDecoder().decode(valid);
    byte[] longer = Arrays.copyOf(bytes, bytes.length + 1);

    assertThatThrownBy(
            () -> Cursor.decode(Base64.getUrlEncoder().withoutPadding().encodeToString(longer)))
        .isInstanceOf(InvalidPageRequestException.class);
  }

  @Test
  void decode_tooLong_isRejectedBeforeDecoding() {
    String encoded = "A".repeat(Cursor.MAX_ENCODED_LENGTH + 1);

    assertThatThrownBy(() -> Cursor.decode(encoded))
        .isInstanceOf(InvalidPageRequestException.class);
  }

  @Test
  void decode_rejectionMessage_doesNotRepeatInput() {
    assertThatThrownBy(() -> Cursor.decode("secret-looking-value"))
        .hasMessageNotContaining("secret-looking-value");
  }

  @Test
  void construct_noValuesOrTooMany_isRejected() {
    assertThatThrownBy(() -> new Cursor(List.of())).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new Cursor(Collections.nCopies(Cursor.MAX_VALUES + 1, "x")))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void construct_nullValue_isRejected() {
    assertThatThrownBy(() -> new Cursor(Arrays.asList("x", null)))
        .isInstanceOf(NullPointerException.class);
  }

  @Test
  void value_returnsTheValueAtThatPosition() {
    Cursor cursor = Cursor.of("2026-12-18T10:00:00.000Z", "42");

    assertThat(cursor.value(0)).isEqualTo("2026-12-18T10:00:00.000Z");
    assertThat(cursor.value(1)).isEqualTo("42");
  }
}
