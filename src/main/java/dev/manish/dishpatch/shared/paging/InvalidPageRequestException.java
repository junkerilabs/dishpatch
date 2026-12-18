package dev.manish.dishpatch.shared.paging;

import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.io.Serial;

/**
 * Thrown when a paging or sorting query parameter cannot be used, such as a negative page number,
 * an unreadable cursor or a sort property outside the endpoint's allow-list.
 *
 * <p>The request is the client's mistake, so the response is 400 with the code {@code
 * INVALID_PAGE_REQUEST}. The message names the parameter and never repeats the rejected value.
 */
public class InvalidPageRequestException extends DomainException {

  @Serial private static final long serialVersionUID = 1L;

  /** The query parameter that was rejected. */
  private final String parameter;

  /**
   * Creates the exception for one query parameter.
   *
   * @param parameter the name of the rejected query parameter
   * @param reason why the value cannot be used, without the value itself
   */
  public InvalidPageRequestException(String parameter, String reason) {
    super(
        PlatformErrorCode.INVALID_PAGE_REQUEST,
        "Invalid query parameter '" + parameter + "': " + reason);
    this.parameter = parameter;
  }

  /**
   * The query parameter that was rejected.
   *
   * @return the parameter name
   */
  public String parameter() {
    return parameter;
  }
}
