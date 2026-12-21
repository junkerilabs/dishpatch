package dev.manish.dishpatch.loyalty.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.loyalty.application.LedgerPosition;
import dev.manish.dishpatch.shared.error.DomainException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The loyalty lists' cursors: what they hold, and that a cursor not handed out is refused. */
class PageCursorTest {

  @Test
  void ledgerCursor_roundTripsTheLastRowsTimeAndId() {
    LedgerPosition position =
        new LedgerPosition(Instant.parse("2026-12-21T05:30:00.123456Z"), UUID.randomUUID());

    assertThat(PageCursor.position(PageCursor.write(position))).isEqualTo(position);
  }

  @Test
  void decode_keepsTheSeparatorInTheLastValue() {
    String cursor = PageCursor.encode("name,asc", "id", "ana~smith");

    assertThat(PageCursor.decode(cursor, 3)).containsExactly("name,asc", "id", "ana~smith");
    assertThat(cursor).doesNotContain("=", "+", "/");
  }

  @ParameterizedTest
  @ValueSource(strings = {"not base64!", "bm90LWVub3VnaA", "MjAyNi0xMi0yMX5ub3QtYW4taWQ"})
  void position_refusesCursorsItDidNotHandOut(String cursor) {
    assertThatThrownBy(() -> PageCursor.position(cursor))
        .isInstanceOfSatisfying(
            DomainException.class,
            refused ->
                assertThat(refused.code()).isEqualTo(LoyaltyErrorCode.LOYALTY_CURSOR_INVALID));
  }

  @Test
  void decode_refusesTooFewValues() {
    String cursor =
        Base64.getUrlEncoder().encodeToString("only~two".getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> PageCursor.decode(cursor, 3)).isInstanceOf(DomainException.class);
  }
}
