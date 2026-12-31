package dev.manish.dishpatch.identity;

import java.time.Instant;
import java.util.Objects;

/**
 * The email, sent to a new address, that asks the user to confirm it.
 *
 * @param to the new address
 * @param name the user's name
 * @param link the page that confirms the address, with the single-use token in it
 * @param expiresAt when the link stops working
 * @param guest whether they are a guest of the restaurant, without a staff role
 */
public record EmailChangeMail(
    String to, String name, String link, Instant expiresAt, boolean guest) {

  /**
   * Checks every part is present.
   *
   * @param to the new address
   * @param name the user's name
   * @param link the page that confirms the address
   * @param expiresAt when the link stops working
   * @param guest whether they are a guest of the restaurant
   */
  public EmailChangeMail {
    Objects.requireNonNull(to, "to");
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(link, "link");
    Objects.requireNonNull(expiresAt, "expiresAt");
  }

  /** Leaves the address and the link out: the link changes the sign-in email until it is used. */
  @Override
  public String toString() {
    return "EmailChangeMail[expiresAt=%s]".formatted(expiresAt);
  }
}
