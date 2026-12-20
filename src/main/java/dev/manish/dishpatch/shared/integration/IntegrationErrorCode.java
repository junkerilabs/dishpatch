package dev.manish.dishpatch.shared.integration;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Errors from integration settings. */
public enum IntegrationErrorCode implements ErrorCode {

  /** A setting or secret the provider does not have, or a value in the wrong form. */
  INTEGRATION_SETTING_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "Integration setting is not valid"),

  /** The integration was turned on before every setting and secret it needs was saved. */
  INTEGRATION_INCOMPLETE(HttpStatus.UNPROCESSABLE_CONTENT, "Integration is missing settings"),

  /** A test or disconnect of an integration the location has not connected. */
  INTEGRATION_NOT_CONNECTED(HttpStatus.NOT_FOUND, "Integration is not connected");

  private final HttpStatus status;
  private final String title;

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
