package dev.manish.dishpatch.shared.error;

import java.io.Serial;
import java.util.Objects;

/**
 * Base class of every exception that ends a request with a known error code.
 *
 * <p>The message becomes the problem's {@code detail} and is returned to the caller, so it explains
 * the problem in plain words and never holds secrets, personal data or the rejected value itself.
 * Subclasses name the business failure, for example {@code CouponLimitReachedException}.
 */
public abstract class DomainException extends RuntimeException {

  @Serial private static final long serialVersionUID = 1L;

  /** The code the response carries. */
  private final transient ErrorCode errorCode;

  /**
   * Creates the exception.
   *
   * @param errorCode the code the response carries
   * @param detail the explanation returned to the caller
   */
  protected DomainException(ErrorCode errorCode, String detail) {
    super(detail);
    this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
  }

  /**
   * Creates the exception with the failure that caused it. The cause is logged, never returned.
   *
   * @param errorCode the code the response carries
   * @param detail the explanation returned to the caller
   * @param cause the underlying failure
   */
  protected DomainException(ErrorCode errorCode, String detail, Throwable cause) {
    super(detail, cause);
    this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
  }

  /**
   * The code the response carries.
   *
   * @return the error code
   */
  public ErrorCode errorCode() {
    return errorCode;
  }
}
