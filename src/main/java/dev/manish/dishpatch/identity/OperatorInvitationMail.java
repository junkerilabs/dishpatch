package dev.manish.dishpatch.identity;

import java.time.Instant;
import java.util.Objects;

/**
 * A link for a platform operator to choose a password: an invitation (KAN-321), or a reset for one
 * who signed in before.
 *
 * @param to the new operator's email address
 * @param name their name
 * @param role their role, in lower case, such as {@code support}
 * @param reset whether they signed in before, so this replaces a password
 * @param link the console page where they choose a password, with the single-use token in it
 * @param expiresAt when the link stops working
 */
public record OperatorInvitationMail(
    String to, String name, String role, boolean reset, String link, Instant expiresAt) {

  /**
   * Checks every part is present.
   *
   * @param to the new operator's email address
   * @param name their name
   * @param role their role
   * @param reset whether this replaces a password
   * @param link the page where they choose a password
   * @param expiresAt when the link stops working
   */
  public OperatorInvitationMail {
    Objects.requireNonNull(to, "to");
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(role, "role");
    Objects.requireNonNull(link, "link");
    Objects.requireNonNull(expiresAt, "expiresAt");
  }

  /** Leaves the address and the link out: the link sets the password until it is used. */
  @Override
  public String toString() {
    return "OperatorInvitationMail[role=%s, expiresAt=%s]".formatted(role, expiresAt);
  }
}
