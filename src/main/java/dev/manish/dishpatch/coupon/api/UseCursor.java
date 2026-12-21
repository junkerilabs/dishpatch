package dev.manish.dishpatch.coupon.api;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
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

  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
  private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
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
    String plain = "%s|%s".formatted(keys.get(CREATED_AT), keys.get(ID));
    return ENCODER.encodeToString(plain.getBytes(StandardCharsets.UTF_8));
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
    try {
      String[] parts = new String(DECODER.decode(cursor), StandardCharsets.UTF_8).split("\\|", -1);
      if (parts.length != 2) {
        throw invalid();
      }
      Map<String, Object> keys = new LinkedHashMap<>();
      keys.put(CREATED_AT, Instant.parse(parts[0]));
      keys.put(ID, UUID.fromString(parts[1]));
      return ScrollPosition.forward(keys);
    } catch (IllegalArgumentException | DateTimeParseException e) {
      throw invalid();
    }
  }

  private static DomainException invalid() {
    return new DomainException(PlatformErrorCode.VALIDATION_FAILED, "The cursor is not valid.");
  }
}
