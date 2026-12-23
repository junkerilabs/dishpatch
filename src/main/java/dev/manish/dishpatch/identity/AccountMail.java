package dev.manish.dishpatch.identity;

/**
 * Sends the emails identity owes a user about their account. Identity calls it from its own
 * side-effect tasks; the notification module implements it, so identity never depends on how mail
 * is sent (ADR 0002). A failure is thrown, and the calling task retries.
 */
public interface AccountMail {

  /**
   * Sends the link that lets a user choose a new password.
   *
   * @param mail the recipient and the link
   */
  void sendPasswordReset(PasswordResetMail mail);

  /**
   * Invites a person to the restaurant's staff, with the link where they choose a password.
   *
   * @param mail the recipient, the role and the link
   */
  void sendInvitation(InvitationMail mail);

  /**
   * Tells a user their password was changed, so they notice when it was not them.
   *
   * @param mail the recipient
   */
  void sendPasswordChanged(PasswordChangedMail mail);

  /**
   * Asks a user to confirm the new address they want to sign in with.
   *
   * @param mail the new address and the link
   */
  void sendEmailChange(EmailChangeMail mail);

  /**
   * Tells the old address that the sign-in email was changed, so the owner notices when it was not
   * them.
   *
   * @param mail the old address
   */
  void sendEmailChanged(EmailChangedMail mail);

  /**
   * Asks a new customer to confirm their email address before they order (KAN-241).
   *
   * @param mail the recipient and the link
   */
  void sendEmailVerification(EmailVerificationMail mail);

  /**
   * Tells the owner of an address that someone tried to sign up with it, with a link to choose a
   * new password (KAN-241).
   *
   * @param mail the recipient and the link
   */
  void sendAccountExists(AccountExistsMail mail);
}
