package dev.manish.dishpatch.identity;

/**
 * Sends the security alerts identity owes platform operators about operator accounts (KAN-243).
 * Identity calls it from its own side-effect task; the notification module implements it, so
 * identity never depends on how mail is sent (ADR 0002). A failure is thrown, and the calling task
 * retries.
 */
public interface OperatorAlertMail {

  /**
   * Tells an operator that something security-sensitive happened to an operator account.
   *
   * @param mail the recipient and what happened
   */
  void sendSecurityAlert(OperatorSecurityAlertMail mail);
}
