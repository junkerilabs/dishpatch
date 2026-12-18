package dev.manish.dishpatch.shared.error;

import org.springframework.web.ErrorResponseException;

/**
 * A business rule or lookup failure that the caller should see as a problem document.
 *
 * <p>It is Spring's {@link ErrorResponseException}, so the global exception handler turns it into
 * the response without a mapping of its own. Modules throw it with one of their {@link ErrorCode}s
 * or subclass it when a failure carries extra problem properties.
 */
public class DomainException extends ErrorResponseException {

  private static final long serialVersionUID = 1L;

  /** The code, kept so callers and tests can match on it without reading the body. */
  private final transient ErrorCode code;

  /**
   * Creates the exception.
   *
   * @param code the error code, which sets the status, title and type
   * @param detail what went wrong in this occurrence, for people to read; never secrets or personal
   *     data
   */
  public DomainException(ErrorCode code, String detail) {
    super(code.status(), code.toProblem(detail), null);
    this.code = code;
  }

  /**
   * The error code this exception was created with.
   *
   * @return the code
   */
  public ErrorCode code() {
    return code;
  }
}
