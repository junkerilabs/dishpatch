package dev.manish.dishpatch.loyalty.api;

import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.loyalty.application.LedgerPosition;
import dev.manish.dishpatch.shared.error.DomainException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/**
 * The opaque cursors of the loyalty lists read by keyset: where the previous page ended, as a few
 * values joined by {@code ~}, in URL-safe Base64, the same shape as the order list's cursor
 * (KAN-97). A ledger cursor is the last row's time and id; a member cursor also names the sort it
 * was made for. It carries no secret; a cursor that does not decode is refused with {@link
 * LoyaltyErrorCode#LOYALTY_CURSOR_INVALID}.
 */
final class PageCursor {

  private static final String SEPARATOR = "~";

  private PageCursor() {}

  /**
   * Writes a ledger page's end as a cursor.
   *
   * @param position the last row the page showed
   * @return the cursor
   */
  static String write(LedgerPosition position) {
    return encode(position.createdAt().toString(), position.id().toString());
  }

  /**
   * Reads a ledger cursor this API handed out.
   *
   * @param cursor the cursor
   * @return the last row the previous page showed
   * @throws DomainException with {@link LoyaltyErrorCode#LOYALTY_CURSOR_INVALID} when it does not
   *     decode
   */
  static LedgerPosition position(String cursor) {
    List<String> parts = decode(cursor, 2);
    try {
      return new LedgerPosition(Instant.parse(parts.get(0)), UUID.fromString(parts.get(1)));
    } catch (IllegalArgumentException | DateTimeParseException notOurs) {
      throw invalid();
    }
  }

  /**
   * Writes values as a cursor. Only the last value may contain the separator.
   *
   * @param parts the values, in order
   * @return the cursor
   */
  static String encode(String... parts) {
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(String.join(SEPARATOR, parts).getBytes(StandardCharsets.UTF_8));
  }

  /**
   * Reads the values back from a cursor this API handed out.
   *
   * @param cursor the cursor
   * @param count how many values it holds
   * @return the values, in order
   * @throws DomainException with {@link LoyaltyErrorCode#LOYALTY_CURSOR_INVALID} when it does not
   *     decode to that many values
   */
  static List<String> decode(String cursor, int count) {
    try {
      String plain = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
      String[] parts = plain.split(SEPARATOR, count);
      if (parts.length != count) {
        throw invalid();
      }
      return Arrays.asList(parts);
    } catch (IllegalArgumentException notBase64) {
      throw invalid();
    }
  }

  /**
   * The refusal of a cursor this API did not hand out.
   *
   * @return the exception to throw
   */
  static DomainException invalid() {
    return new DomainException(
        LoyaltyErrorCode.LOYALTY_CURSOR_INVALID, "Use the nextCursor value from the previous page");
  }
}
