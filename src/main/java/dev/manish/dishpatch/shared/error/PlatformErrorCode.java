package dev.manish.dishpatch.shared.error;

import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;

/** Error codes the platform itself returns, independent of any business module. */
public enum PlatformErrorCode implements ErrorCode {

  /** The request could not be read, for example a body that is not valid JSON. */
  MALFORMED_REQUEST(HttpStatus.BAD_REQUEST, "Malformed request"),

  /** A paging or sorting query parameter cannot be used. */
  INVALID_PAGE_REQUEST(HttpStatus.BAD_REQUEST, "Invalid paging or sorting parameter"),

  /** One or more request values break a validation rule; the problem lists each one. */
  VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "Request validation failed"),

  /** The caller may not perform this request. */
  ACCESS_DENIED(HttpStatus.FORBIDDEN, "Access denied"),

  /** A state-changing request arrived without a valid CSRF token. */
  CSRF_TOKEN_INVALID(HttpStatus.FORBIDDEN, "Missing or invalid CSRF token"),

  /** No endpoint matches the path. */
  NOT_FOUND(HttpStatus.NOT_FOUND, "Resource not found"),

  /** The endpoint exists but does not accept this HTTP method. */
  METHOD_NOT_ALLOWED(HttpStatus.METHOD_NOT_ALLOWED, "Method not allowed"),

  /** The endpoint cannot produce any media type the caller accepts. */
  NOT_ACCEPTABLE(HttpStatus.NOT_ACCEPTABLE, "Not acceptable"),

  /** The request body or an uploaded file is larger than allowed. */
  PAYLOAD_TOO_LARGE(HttpStatus.CONTENT_TOO_LARGE, "Payload too large"),

  /** The endpoint does not accept the request's content type. */
  UNSUPPORTED_MEDIA_TYPE(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Unsupported media type"),

  /**
   * Any other client error. The response keeps the status HTTP defines for it, so 400 here is only
   * the nominal value for the catalogue.
   */
  REQUEST_REJECTED(HttpStatus.BAD_REQUEST, "Request rejected"),

  /** An unexpected failure. The detail is generic and the cause is in the logs. */
  INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "Internal server error"),

  /** A dependency, such as a free database connection, is not available right now. */
  SERVICE_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Service temporarily unavailable");

  /** The status the code is returned with. */
  private final HttpStatus status;

  /** The summary that is the same for every occurrence. */
  private final String title;

  /**
   * Declares a code.
   *
   * @param status the status the code is returned with
   * @param title the summary that is the same for every occurrence
   */
  PlatformErrorCode(HttpStatus status, String title) {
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

  /**
   * The platform code for a status the framework or the servlet container chose, used when no more
   * specific code applies.
   *
   * @param status the response status
   * @return the matching code, {@link #INTERNAL_ERROR} for other server errors and {@link
   *     #REQUEST_REJECTED} for other client errors
   */
  public static PlatformErrorCode forStatus(HttpStatusCode status) {
    return switch (status.value()) {
      case 400 -> MALFORMED_REQUEST;
      case 403 -> ACCESS_DENIED;
      case 404 -> NOT_FOUND;
      case 405 -> METHOD_NOT_ALLOWED;
      case 406 -> NOT_ACCEPTABLE;
      case 413 -> PAYLOAD_TOO_LARGE;
      case 415 -> UNSUPPORTED_MEDIA_TYPE;
      case 503 -> SERVICE_UNAVAILABLE;
      default -> status.is5xxServerError() ? INTERNAL_ERROR : REQUEST_REJECTED;
    };
  }
}
