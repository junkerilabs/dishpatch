package dev.manish.dishpatch.identity.domain;

/**
 * What an emailed link's token is for (KAN-251). Each purpose is its own pool: asking for a reset
 * must not spend a pending invitation, and the other way round. Each endpoint accepts only the
 * purposes meant for it.
 */
public enum PasswordResetTokenPurpose {

  /** A forgotten-password link the account holder asked for. */
  RESET,

  /** A staff invitation link to choose a first password. */
  INVITATION,

  /** A link that confirms a customer's email address. It never sets a password. */
  VERIFICATION;

  /**
   * Whether a link of this purpose may choose a password.
   *
   * @return true for reset and invitation links
   */
  public boolean setsPassword() {
    return this != VERIFICATION;
  }
}
