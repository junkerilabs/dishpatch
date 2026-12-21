package dev.manish.dishpatch.order.api;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.application.OrderQueries.Position;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.web.TimeIdCursor;

/**
 * The opaque cursor of the order list (KAN-97): the last order a page showed, as its placed time
 * and id, in URL-safe Base64. It carries no secret; a cursor that does not decode is refused.
 */
final class OrderCursor {

  private OrderCursor() {}

  /**
   * Writes a page's end as a cursor.
   *
   * @param position the last order the page showed
   * @return the cursor
   */
  static String write(Position position) {
    return new TimeIdCursor(position.placedAt(), position.id()).encode();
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
    return TimeIdCursor.decode(cursor)
        .map(end -> new Position(end.at(), end.id()))
        .orElseThrow(OrderCursor::invalid);
  }

  private static DomainException invalid() {
    return new DomainException(
        OrderErrorCode.ORDER_CURSOR_INVALID, "Use the nextCursor value from the previous page");
  }
}
