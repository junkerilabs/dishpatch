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

  /** The location turned its order emails off, so a receipt cannot be sent again (KAN-351). */
  ORDER_EMAILS_OFF(HttpStatus.UNPROCESSABLE_CONTENT, "Order emails are off");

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
