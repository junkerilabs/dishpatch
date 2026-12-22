package dev.manish.dishpatch.shared.persistence;

import java.util.Locale;

/** Search text turned into a SQL {@code LIKE} pattern, for queries that say {@code escape '\'}. */
public final class LikePatterns {

  private LikePatterns() {}

  /**
   * A pattern that matches values containing the text, in lower case, with {@code %}, {@code _} and
   * the escape character taken literally.
   *
   * @param text what was typed, or {@code null}
   * @return the pattern, or {@code null} when there is nothing to search for
   */
  public static String containing(String text) {
    if (text == null || text.isBlank()) {
      return null;
    }
    String escaped =
        text.strip()
            .toLowerCase(Locale.ROOT)
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_");
    return "%%%s%%".formatted(escaped);
  }
}
