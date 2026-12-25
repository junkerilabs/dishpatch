package dev.manish.dishpatch.loyalty.infrastructure;

import java.util.Map;

/**
 * Text that staff look a member up by. Lists show member emails masked (KAN-262), so an email
 * counts only when it is whole: a match on part of it would let repeated searches spell out what
 * the mask hides (KAN-276).
 *
 * @param namePattern a {@code LIKE} pattern for the lower-case name, with {@code \} escaping
 * @param email the text as a whole lower-case email
 */
public record MemberText(String namePattern, String email) {

  /** The values by the names that a condition uses. */
  Map<String, Object> params() {
    return Map.of("namePattern", namePattern, "email", email);
  }
}
