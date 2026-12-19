package dev.manish.dishpatch.identity;

import java.util.Objects;

/**
 * The email, sent to the old address, that says the sign-in email was changed.
 *
 * @param to the old address
 * @param name the user's name
 */
public record EmailChangedMail(String to, String name) {

  /**
   * Checks every part is present.
   *
   * @param to the old address
   * @param name the user's name
   */
  public EmailChangedMail {
    Objects.requireNonNull(to, "to");
    Objects.requireNonNull(name, "name");
  }

  /** Leaves the address and name out of logs. */
  @Override
  public String toString() {
    return "EmailChangedMail[]";
  }
}
