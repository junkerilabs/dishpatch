package dev.manish.dishpatch.shared.web;

import java.io.IOException;

/**
 * Thrown while reading a request body that has grown past the limit for its route.
 *
 * <p>It is an {@link IOException} because it comes out of the body's input stream. JSON and byte
 * readers wrap it, so the exception handler looks for it in the cause chain.
 */
public class RequestBodyTooLargeException extends IOException {

  private static final long serialVersionUID = 1L;

  /** The limit that was exceeded, in bytes. */
  private final long limitBytes;

  /**
   * Creates the exception.
   *
   * @param limitBytes the limit that was exceeded, in bytes
   */
  public RequestBodyTooLargeException(long limitBytes) {
    super(detail(limitBytes));
    this.limitBytes = limitBytes;
  }

  /**
   * The limit that was exceeded.
   *
   * @return the limit in bytes
   */
  public long limitBytes() {
    return limitBytes;
  }

  /**
   * The explanation returned to the caller. It states the limit and nothing about the body.
   *
   * @param limitBytes the limit in bytes
   * @return the detail text
   */
  public static String detail(long limitBytes) {
    return "The request body is larger than the " + limitBytes + "-byte limit for this endpoint.";
  }
}
