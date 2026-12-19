package dev.manish.dishpatch.identity;

import java.util.Objects;

/**
 * The email that confirms a password change or reset.
 *
 * @param to the user's email address
 * @param name the user's name
 */
public record PasswordChangedMail(String to, String name) {

  /**
   * Checks every part is present.
   *
   * @param to the user's email address
   * @param name the user's name
   */
  public PasswordChangedMail {
    Objects.requireNonNull(to, "to");
    Objects.requireNonNull(name, "name");
  }

  /** Leaves the address and name out of logs. */
  @Override
  public String toString() {
    return "PasswordChangedMail[]";
  }
}
