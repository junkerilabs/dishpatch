package dev.manish.dishpatch.notification;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Why a restaurant's mail settings cannot be saved, or an email cannot be sent. */
public enum NotificationErrorCode implements ErrorCode {

  /**
   * The SMTP host or user name changed but no new password was entered, so saving would send the
   * stored password to a different server or account (KAN-265).
   */
  MAIL_PASSWORD_REQUIRED(
      HttpStatus.UNPROCESSABLE_CONTENT, "Enter the password again for the new mail server"),

  /** The restaurant's own mail server has no TLS or no public address, so it is not used. */
  MAIL_SERVER_NOT_ALLOWED(
      HttpStatus.UNPROCESSABLE_CONTENT, "Use a mail server with a public address and TLS"),

  /** The restaurant's own mail server could not be found, or did not answer as one. */
  MAIL_SERVER_UNREACHABLE(
      HttpStatus.UNPROCESSABLE_CONTENT,
      "The mail server did not answer. Check its name, port and security"),

  /** The restaurant's own mail server did not sign the account in. */
  MAIL_SIGN_IN_REFUSED(
      HttpStatus.UNPROCESSABLE_CONTENT, "The mail server refused the user name or password"),

  /** The restaurant's own mail server signed the account in but did not take the test email. */
  MAIL_NOT_ACCEPTED(
      HttpStatus.UNPROCESSABLE_CONTENT,
      "The mail server did not take the email. Check the sender address"),

  /** A guest asked for messages about an order that is finished or cancelled (KAN-414). */
  ORDER_OVER(HttpStatus.CONFLICT, "The order is finished"),

  /** Someone who is no owner asked to hear about disputes, which only owners see (KAN-371). */
  PUSH_EVENT_OWNERS_ONLY(HttpStatus.FORBIDDEN, "Only owners are told about card disputes"),

  /** The mail server did not take a receipt that staff wait for (KAN-493). */
  MAIL_NOT_SENT(HttpStatus.BAD_GATEWAY, "The email was not sent. Check the address and try again");

  private final HttpStatus status;
  private final String title;

  /** Binds the code to the status it is sent with and the title people read. */
  NotificationErrorCode(HttpStatus status, String title) {
    this.status = status;
    this.title = title;
  }

  @Override
  public HttpStatus status() {
    return status;
  }

  @Override
  public String title() {
    return title;
  }
}
