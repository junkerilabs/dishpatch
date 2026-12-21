package dev.manish.dishpatch.printing.domain;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Error codes the printing module returns. */
public enum PrintingErrorCode implements ErrorCode {

  /** The document is larger than one printer frame can carry. */
  PRINT_JOB_TOO_LARGE(HttpStatus.UNPROCESSABLE_CONTENT, "Print job too large");

  private final HttpStatus status;
  private final String title;

  /** Binds each code to the status it is sent with and the title people read. */
  PrintingErrorCode(HttpStatus status, String title) {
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
