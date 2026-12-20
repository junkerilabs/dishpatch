package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.application.OrderQueries.Position;
import dev.manish.dishpatch.shared.error.DomainException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.UUID;

/**
 * The opaque cursor of the order list (KAN-97): the last order a page showed, as its placed time
 * and id, in URL-safe Base64. It carries no secret; a cursor that does not decode is refused.
 */
final class OrderCursor {

  private static final char SEPARATOR = '~';

  private OrderCursor() {}

  /**
   * Writes a page's end as a cursor.
   *
   * @param position the last order the page showed
   * @return the cursor
   */
  static String write(Position position) {
    String plain = position.placedAt().toString() + SEPARATOR + position.id();
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(plain.getBytes(StandardCharsets.UTF_8));
  }

  /**
   * Reads a cursor this API handed out.
   *
   * @param cursor the cursor
   * @return the last order the previous page showed
   * @throws DomainException with {@link OrderErrorCode#ORDER_CURSOR_INVALID} when it does not
   *     decode
   */
  static Position read(String cursor) {
    try {
      String plain = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
      int split = plain.indexOf(SEPARATOR);
      if (split < 0) {
        throw invalid();
      }
      return new Position(
          Instant.parse(plain.substring(0, split)), UUID.fromString(plain.substring(split + 1)));
    } catch (IllegalArgumentException | DateTimeParseException notOurs) {
      throw invalid();
    }
  }

  private static DomainException invalid() {
    return new DomainException(
        OrderErrorCode.ORDER_CURSOR_INVALID, "Use the nextCursor value from the previous page");
  }
}
