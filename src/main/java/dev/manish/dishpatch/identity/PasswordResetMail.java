package dev.manish.dishpatch.identity;

import java.time.Instant;
import java.util.Objects;

/**
 * A password reset email.
 *
 * @param to the user's email address
 * @param name the user's name
 * @param link the page that takes the new password, with the single-use token in it
 * @param expiresAt when the link stops working
 */
public record PasswordResetMail(String to, String name, String link, Instant expiresAt) {

  /**
   * Checks every part is present.
   *
   * @param to the user's email address
   * @param name the user's name
   * @param link the page that takes the new password
   * @param expiresAt when the link stops working
   */
  public PasswordResetMail {
    Objects.requireNonNull(to, "to");
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(link, "link");
    Objects.requireNonNull(expiresAt, "expiresAt");
  }

  /** Leaves the address and the link out: the link resets the password until it is used. */
  @Override
  public String toString() {
    return "PasswordResetMail[expiresAt=%s]".formatted(expiresAt);
  }
}
