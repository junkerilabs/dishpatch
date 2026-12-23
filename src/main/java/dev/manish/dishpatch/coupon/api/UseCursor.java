package dev.manish.dishpatch.coupon.api;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.web.TimeIdCursor;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.KeysetScrollPosition;
import org.springframework.data.domain.ScrollPosition;

/**
 * The opaque cursor of a page of coupon uses: the time and id of the last use on the page, so the
 * next page starts after it however many uses arrive meanwhile.
 */
final class UseCursor {

  private static final String CREATED_AT = "createdAt";
  private static final String ID = "id";

  private UseCursor() {}

  /**
   * The cursor for the page after a position.
   *
   * @param position the position of the last use on a page
   * @return the cursor
   */
  static String encode(ScrollPosition position) {
    Map<String, Object> keys = ((KeysetScrollPosition) position).getKeys();
    return new TimeIdCursor((Instant) keys.get(CREATED_AT), (UUID) keys.get(ID)).encode();
  }

  /**
   * The position a cursor stands for, or the first page with none.
   *
   * @param cursor the cursor from the last page, or null for the first page
   * @return the position
   * @throws DomainException with {@link PlatformErrorCode#VALIDATION_FAILED} for a cursor this API
   *     did not make
   */
  static ScrollPosition decode(String cursor) {
    if (cursor == null || cursor.isBlank()) {
      return ScrollPosition.keyset();
    }
    TimeIdCursor end = TimeIdCursor.decode(cursor).orElseThrow(UseCursor::invalid);
    Map<String, Object> keys = new LinkedHashMap<>();
    keys.put(CREATED_AT, end.at());
    keys.put(ID, end.id());
    return ScrollPosition.forward(keys);
  }

  private static DomainException invalid() {
    return new DomainException(PlatformErrorCode.VALIDATION_FAILED, "The cursor is not valid.");
  }
}
