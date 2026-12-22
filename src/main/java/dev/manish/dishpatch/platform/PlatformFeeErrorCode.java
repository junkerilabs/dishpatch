package dev.manish.dishpatch.platform;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Errors from the platform's fee tiers and processing rates (KAN-216). */
public enum PlatformFeeErrorCode implements ErrorCode {

  /**
   * The row already took effect, so orders may have been priced with it. A new row with a later
   * date replaces it instead.
   */
  FEE_ROW_IN_EFFECT(HttpStatus.CONFLICT, "This fee row is already in effect"),

  /** A new or changed row would take effect in the past, which would rewrite history. */
  FEE_EFFECTIVE_DATE_PAST(HttpStatus.UNPROCESSABLE_CONTENT, "A fee row cannot start in the past"),

  /** The amounts or the location of a row do not agree, such as two different currencies. */
  FEE_ROW_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "The fee row is not valid"),

  /** No tier or rate is configured for the currency, so no fee can be worked out. */
  FEES_NOT_CONFIGURED(
      HttpStatus.UNPROCESSABLE_CONTENT, "Fees are not configured for this currency");

  private final HttpStatus status;
  private final String title;

  /** Binds each code to the status it is sent with and the title people read. */
  PlatformFeeErrorCode(HttpStatus status, String title) {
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
