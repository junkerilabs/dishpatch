package dev.manish.dishpatch.shared.paging;

import java.io.Serial;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * Thrown when a paging or sorting query parameter cannot be used, such as a negative page number,
 * an unreadable cursor or a sort property outside the endpoint's allow-list.
 *
 * <p>The request is the client's mistake, so the response is 400. The message names the parameter
 * and never repeats the rejected value.
 */
@ResponseStatus(HttpStatus.BAD_REQUEST)
public class InvalidPageRequestException extends RuntimeException {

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
    super("Invalid query parameter '" + parameter + "': " + reason);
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
