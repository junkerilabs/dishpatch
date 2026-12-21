package dev.manish.dishpatch.identity.application;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.UserStatus;
import java.util.Locale;

/**
 * The filters of the staff user list. Each one left out matches every user.
 *
 * @param role only users holding this role
 * @param status only users in this status
 * @param text only users whose name or email contains this text, in any case
 */
public record UserSearch(Role role, UserStatus status, String text) {

  /**
   * The text as a lower-case {@code LIKE} pattern with its wildcards escaped by {@code \\}.
   *
   * @return the pattern, or null when there is no text
   */
  String pattern() {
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
