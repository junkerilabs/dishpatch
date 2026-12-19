package dev.manish.dishpatch.identity;

import java.time.Instant;
import java.util.Objects;

/**
 * An invitation to join the restaurant's staff.
 *
 * @param to the invited person's email address
 * @param name the invited person's name
 * @param role the role they are invited to, in lower case, such as {@code manager}
 * @param link the page where they choose a password, with the single-use token in it
 * @param expiresAt when the link stops working
 */
public record InvitationMail(String to, String name, String role, String link, Instant expiresAt) {

  /**
   * Checks every part is present.
   *
   * @param to the invited person's email address
   * @param name the invited person's name
   * @param role the role they are invited to
   * @param link the page where they choose a password
   * @param expiresAt when the link stops working
   */
  public InvitationMail {
    Objects.requireNonNull(to, "to");
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(role, "role");
    Objects.requireNonNull(link, "link");
    Objects.requireNonNull(expiresAt, "expiresAt");
  }

  /** Leaves the address and the link out: the link sets the password until it is used. */
  @Override
  public String toString() {
    return "InvitationMail[role=%s, expiresAt=%s]".formatted(role, expiresAt);
  }
}
