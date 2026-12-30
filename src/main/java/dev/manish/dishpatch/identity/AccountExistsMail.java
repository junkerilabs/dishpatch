package dev.manish.dishpatch.identity;

import java.time.Instant;
import java.util.Objects;

/**
 * Tells the owner of an address that someone tried to sign up with it, and offers a link to choose
 * a new password in case they lost access (KAN-241). Only the owner's inbox learns that the account
 * exists; the sign-up answers the same way as for a new address.
 *
 * @param to the account's email address
 * @param name the account holder's name
 * @param link the page that takes a new password, with the single-use token in it
 * @param expiresAt when the link stops working
 * @param guest whether they are a guest of the restaurant, without a staff role
 */
public record AccountExistsMail(
    String to, String name, String link, Instant expiresAt, boolean guest) {

  /**
   * Checks every part is present.
   *
   * @param to the account's email address
   * @param name the account holder's name
   * @param link the page that takes a new password
   * @param expiresAt when the link stops working
   * @param guest whether they are a guest of the restaurant
   */
  public AccountExistsMail {
    Objects.requireNonNull(to, "to");
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(link, "link");
    Objects.requireNonNull(expiresAt, "expiresAt");
  }

  /** Leaves the address and the link out: the link resets the password until it is used. */
  @Override
  public String toString() {
    return "AccountExistsMail[expiresAt=%s]".formatted(expiresAt);
  }
}
