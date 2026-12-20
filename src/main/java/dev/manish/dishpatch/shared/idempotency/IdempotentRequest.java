package dev.manish.dishpatch.shared.idempotency;

import dev.manish.dishpatch.shared.error.DomainException;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One request that carries an idempotency key.
 *
 * @param operation what the request does
 * @param caller who sent it, such as a user id or a guest's checkout session; keys are scoped to
 *     the caller, so one caller can never replay another's response
 * @param key the {@code Idempotency-Key} header as sent
 * @param body the parsed request body; two requests are the same when their bodies serialize to the
 *     same JSON, whatever the order or spacing of the original text
 */
public record IdempotentRequest(
    IdempotentOperation operation, String caller, String key, Object body) {

  /** The HTTP header clients send the key in. */
  public static final String HEADER = "Idempotency-Key";

  // Visible ASCII, as for other header tokens; a UUID is the usual choice.
  private static final Pattern KEY = Pattern.compile("[\\x21-\\x7E]{1,255}");

  /**
   * Checks the parts.
   *
   * @throws NullPointerException if the operation, caller, key or body is null
   * @throws IllegalArgumentException if the caller is blank or longer than 200 characters
   * @throws DomainException with {@link IdempotencyErrorCode#IDEMPOTENCY_KEY_INVALID} if the key is
   *     not 1 to 255 visible ASCII characters
   */
  public IdempotentRequest {
    Objects.requireNonNull(operation, "operation");
    Objects.requireNonNull(caller, "caller");
    Objects.requireNonNull(key, "key");
    Objects.requireNonNull(body, "body");
    if (caller.isBlank() || caller.length() > 200) {
      throw new IllegalArgumentException("caller must be 1 to 200 characters");
    }
    if (!KEY.matcher(key).matches()) {
      throw invalidKey();
    }
  }

  /**
   * Builds the request from a header that may be missing, as {@code @RequestHeader(required =
   * false)} gives it, so a missing key gets the same problem document as a bad one.
   *
   * @param operation what the request does
   * @param caller who sent it
   * @param key the header, or null when it was not sent
   * @param body the parsed request body
   * @return the request
   * @throws DomainException with {@link IdempotencyErrorCode#IDEMPOTENCY_KEY_INVALID} if the key is
   *     missing or invalid
   */
  public static IdempotentRequest of(
      IdempotentOperation operation, String caller, String key, Object body) {
    if (key == null) {
      throw invalidKey();
    }
    return new IdempotentRequest(operation, caller, key, body);
  }

  /**
   * The refusal for a missing or malformed key.
   *
   * @return the exception to throw
   */
  private static DomainException invalidKey() {
    return new DomainException(
        IdempotencyErrorCode.IDEMPOTENCY_KEY_INVALID,
        "Send an %s header of 1 to 255 visible ASCII characters, such as a UUID".formatted(HEADER));
  }
}
