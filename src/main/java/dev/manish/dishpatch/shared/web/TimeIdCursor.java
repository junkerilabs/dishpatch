package dev.manish.dishpatch.shared.web;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The opaque cursor of a keyset page ordered by a time and an id: the last row a page showed, in
 * URL-safe Base64. It carries no secret. Each list maps a cursor that does not decode to its own
 * error, so this type only says whether it decoded.
 *
 * @param at the time of the last row on the page
 * @param id the id of the last row on the page
 */
public record TimeIdCursor(Instant at, UUID id) {

  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
  private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
  private static final String SEPARATOR = "~";

  /**
   * A cursor for the row at a time with an id.
   *
   * @param at the time of the row
   * @param id the id of the row
   */
  public TimeIdCursor {
    Objects.requireNonNull(at, "at");
    Objects.requireNonNull(id, "id");
  }

  /**
   * The cursor as the client sees it.
   *
   * @return URL-safe Base64 text without padding
   */
  public String encode() {
    String plain = "%s%s%s".formatted(at, SEPARATOR, id);
    return ENCODER.encodeToString(plain.getBytes(StandardCharsets.UTF_8));
  }

  /**
   * The cursor that a client sent back.
   *
   * @param text the cursor text
   * @return the cursor, or empty when the text is not one that {@link #encode()} made
   */
  public static Optional<TimeIdCursor> decode(String text) {
    if (text == null || text.isBlank()) {
      return Optional.empty();
    }
    try {
      String plain = new String(DECODER.decode(text), StandardCharsets.UTF_8);
      String[] parts = plain.split(SEPARATOR, -1);
      if (parts.length != 2) {
        return Optional.empty();
      }
      return Optional.of(new TimeIdCursor(Instant.parse(parts[0]), UUID.fromString(parts[1])));
    } catch (IllegalArgumentException | DateTimeParseException notOurs) {
      return Optional.empty();
    }
  }
}
