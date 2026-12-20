package dev.manish.dishpatch.shared.idempotency;

import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;

/**
 * The response to an idempotent request, either just produced or saved from the first request with
 * the same key.
 *
 * @param status the status the first request was answered with
 * @param body the body the first request was answered with
 * @param replayed whether this is a saved response rather than a new one
 * @param <T> the body type
 */
public record IdempotentResponse<T>(HttpStatusCode status, T body, boolean replayed) {

  /** Header set on a replayed response, as Stripe does, so clients can tell the two apart. */
  public static final String REPLAYED_HEADER = "Idempotent-Replayed";

  /**
   * The response for a controller to return.
   *
   * @return the status and body, with {@code Idempotent-Replayed: true} on a replay
   */
  public ResponseEntity<T> toResponseEntity() {
    ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
    if (replayed) {
      builder.header(REPLAYED_HEADER, "true");
    }
    return builder.body(body);
  }
}
