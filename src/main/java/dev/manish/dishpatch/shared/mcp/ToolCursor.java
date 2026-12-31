package dev.manish.dishpatch.shared.mcp;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.TimeIdCursor;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Page;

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
   * Writes the end of a page of a list that isn't ordered by time.
   *
   * @param end where the page ended, in the list's own words
   * @param person who got it
   * @return the cursor
   */
  public static String write(String end, StaffMember person) {
    String position =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(end.getBytes(StandardCharsets.UTF_8));
    return "%s%s%s".formatted(position, SEPARATOR, mark(position, person));
  }

  /**
   * Reads a cursor of such a list.
   *
   * @param cursor what the assistant sent, or nothing for the first page
   * @param person who is asking
   * @return where their last page ended, or empty for the first page
   * @throws DomainException with {@code VALIDATION_FAILED} when this person got no such cursor
   */
  public static Optional<String> readText(@Nullable String cursor, StaffMember person) {
    return position(cursor, person)
        .map(position ->
            new String(Base64.getUrlDecoder().decode(position), StandardCharsets.UTF_8));
  }

  /**
   * Writes the number of the next page.
   *
   * @param page the page just shown
   * @param person who got it
   * @return the cursor, or nothing when it was the last
   */
  public static @Nullable String nextPage(Page<?> page, StaffMember person) {
    return page.hasNext() ? write(Integer.toString(page.getNumber() + 1), person) : null;
  }

  /**
   * Reads the number of a page.
   *
   * @param cursor what the assistant sent, or nothing for the first page
   * @param person who is asking
   * @return the page, from 0
   * @throws DomainException with {@code VALIDATION_FAILED} when this person got no such cursor
   */
  public static int page(@Nullable String cursor, StaffMember person) {
    try {
      return readText(cursor, person).map(Integer::valueOf).orElse(0);
    } catch (NumberFormatException otherList) {
      throw unknown();
    }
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
    return position(cursor, person)
        .map(position -> TimeIdCursor.decode(position).orElseThrow(ToolCursor::unknown));
  }

  private static Optional<String> position(@Nullable String cursor, StaffMember person) {
    if (cursor == null || cursor.isBlank()) {
      return Optional.empty();
    }
    int end = cursor.lastIndexOf(SEPARATOR);
    if (end < 0 || !cursor.substring(end + 1).equals(mark(cursor.substring(0, end), person))) {
      throw unknown();
    }
    return Optional.of(cursor.substring(0, end));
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
