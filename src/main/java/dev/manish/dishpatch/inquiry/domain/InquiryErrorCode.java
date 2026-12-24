package dev.manish.dishpatch.inquiry.domain;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** The inquiry module's problem codes (CONTRIBUTING, Errors). */
public enum InquiryErrorCode implements ErrorCode {

  /** The location takes no catering inquiries. */
  CATERING_INQUIRIES_OFF(HttpStatus.UNPROCESSABLE_CONTENT, "No catering inquiries here"),

  /** The event is over or more than two years away. */
  INVALID_EVENT_TIME(HttpStatus.UNPROCESSABLE_CONTENT, "Event time not accepted");

  private final HttpStatus status;
  private final String title;

  InquiryErrorCode(HttpStatus status, String title) {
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
