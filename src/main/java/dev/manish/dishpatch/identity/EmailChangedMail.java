package dev.manish.dishpatch.identity;

import java.util.Objects;

/**
 * The email, sent to the old address, that says the sign-in email was changed.
 *
 * @param to the old address
 * @param name the user's name
 * @param guest whether they are a guest of the restaurant, without a staff role
 */
public record EmailChangedMail(String to, String name, boolean guest) {

  /**
   * Checks every part is present.
   *
   * @param to the old address
   * @param name the user's name
   * @param guest whether they are a guest of the restaurant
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
