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
 * @param guest whether they are a guest of the restaurant, without a staff role
 */
public record PasswordResetMail(
    String to, String name, String link, Instant expiresAt, boolean guest) {

  /**
   * Checks every part is present.
   *
   * @param to the user's email address
   * @param name the user's name
   * @param link the page that takes the new password
   * @param expiresAt when the link stops working
   * @param guest whether they are a guest of the restaurant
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
