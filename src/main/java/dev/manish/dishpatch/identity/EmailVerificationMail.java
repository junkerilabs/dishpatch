package dev.manish.dishpatch.identity;

import java.time.Instant;
import java.util.Objects;

/**
 * An email that asks a new customer to confirm their address (KAN-241).
 *
 * @param to the user's email address
 * @param name the user's name
 * @param link the page that confirms the address, with the single-use token in it
 * @param expiresAt when the link stops working
 * @param guest whether they are a guest of the restaurant, without a staff role
 */
public record EmailVerificationMail(
    String to, String name, String link, Instant expiresAt, boolean guest) {

  /**
   * Checks every part is present.
   *
   * @param to the user's email address
   * @param name the user's name
   * @param link the page that confirms the address
   * @param expiresAt when the link stops working
   * @param guest whether they are a guest of the restaurant
   */
  public EmailVerificationMail {
    Objects.requireNonNull(to, "to");
    Objects.requireNonNull(name, "name");
    Objects.requireNonNull(link, "link");
    Objects.requireNonNull(expiresAt, "expiresAt");
  }

  /** Leaves the address and the link out: the link works until it is used. */
  @Override
  public String toString() {
    return "EmailVerificationMail[expiresAt=%s]".formatted(expiresAt);
  }
}
