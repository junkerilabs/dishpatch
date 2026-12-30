package dev.manish.dishpatch.shared.mcp;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.TimeIdCursor;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Where a tool's next page starts, for the person who got the page and nobody else. What a page
 * holds is limited to what its reader may see either way.
 */
public final class ToolCursor {

  private static final String SEPARATOR = ".";
  private static final int MARK_LENGTH = 16;

  private ToolCursor() {}

  /**
   * Writes the end of a page.
   *
   * @param end the last row it showed
   * @param person who got it
   * @return the cursor
   */
  public static String write(TimeIdCursor end, StaffMember person) {
    String position = end.encode();
    return "%s%s%s".formatted(position, SEPARATOR, mark(position, person));
  }

  /**
   * Reads a cursor.
   *
   * @param cursor what the assistant sent, or nothing for the first page
   * @param person who is asking
   * @return the last row they saw, or empty for the first page
   * @throws DomainException with {@code VALIDATION_FAILED} when this person got no such cursor
   */
  public static Optional<TimeIdCursor> read(@Nullable String cursor, StaffMember person) {
    if (cursor == null || cursor.isBlank()) {
      return Optional.empty();
    }
    int end = cursor.lastIndexOf(SEPARATOR);
    if (end < 0 || !cursor.substring(end + 1).equals(mark(cursor.substring(0, end), person))) {
      throw unknown();
    }
    return Optional.of(
        TimeIdCursor.decode(cursor.substring(0, end)).orElseThrow(ToolCursor::unknown));
  }

  private static DomainException unknown() {
    return new DomainException(
        PlatformErrorCode.VALIDATION_FAILED,
        "Use the nextCursor of the previous answer as it is, or leave the cursor out");
  }

  private static String mark(String position, StaffMember person) {
    return OpaqueTokens.hash("%s%s".formatted(position, person.userId())).substring(0, MARK_LENGTH);
  }
}
