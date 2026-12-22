package dev.manish.dishpatch.order.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.application.OrderQueries.Position;
import dev.manish.dishpatch.shared.error.DomainException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OrderCursorTest {

  @Test
  void cursors_readBackToThePageEnd() {
    Position end = new Position(Instant.parse("2027-03-15T16:00:00.123456Z"), UUID.randomUUID());

    String cursor = OrderCursor.write(end);

    assertThat(cursor).doesNotContain("=", "+", "/");
    assertThat(OrderCursor.read(cursor)).isEqualTo(end);
  }

  @ParameterizedTest
  @ValueSource(strings = {"not base64!", "bm8tc2VwYXJhdG9y", "eWVzdGVyZGF5fjEyMw"})
  void otherCursors_areRefused(String cursor) {
    assertThatThrownBy(() -> OrderCursor.read(cursor))
        .isInstanceOfSatisfying(
            DomainException.class,
            e -> assertThat(e.code()).isEqualTo(OrderErrorCode.ORDER_CURSOR_INVALID));
  }

  @Test
  void goodTimeWithBadId_isRefused() {
    String cursor =
        Base64.getUrlEncoder()
            .encodeToString("2027-03-15T16:00:00Z~not-an-id".getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> OrderCursor.read(cursor)).isInstanceOf(DomainException.class);
  }
}
