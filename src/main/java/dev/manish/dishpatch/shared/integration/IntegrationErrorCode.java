package dev.manish.dishpatch.shared.integration;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Errors from integration settings. */
public enum IntegrationErrorCode implements ErrorCode {

  /** A setting or secret the provider does not have, or a value in the wrong form. */
  INTEGRATION_SETTING_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "Integration setting is not valid"),

  /** The integration was turned on before every setting and secret it needs was saved. */
  INTEGRATION_INCOMPLETE(HttpStatus.UNPROCESSABLE_CONTENT, "Integration is missing settings");

  private final HttpStatus status;
  private final String title;

  /**
   * Pairs a code with the HTTP status and problem title it is reported with.
   *
   * @param status the HTTP status of the error response
   * @param title the short, fixed title of the problem
   */
  IntegrationErrorCode(HttpStatus status, String title) {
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
