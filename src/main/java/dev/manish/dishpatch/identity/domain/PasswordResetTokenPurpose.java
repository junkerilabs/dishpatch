package dev.manish.dishpatch.identity.domain;

/**
 * What a password token is for (KAN-251). Reset and invitation links share the reset endpoint but
 * not a token pool: asking for a reset must not spend a pending invitation, and the other way
 * round.
 */
public enum PasswordResetTokenPurpose {

  /** A forgotten-password link the account holder asked for. */
  RESET,

  /** A staff invitation link to choose a first password. */
  INVITATION
}
