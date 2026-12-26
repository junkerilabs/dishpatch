package dev.manish.dishpatch.shared.jobs;

import dev.manish.dishpatch.shared.logging.LogFields;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.slf4j.MDC;

/**
 * Where a task was scheduled from: a request, and the trace that request belongs to.
 *
 * <p>Both are kept in the one text that task data already stores as its request id, so a task needs
 * no field of its own for tracing and one stored before tracing existed still reads. A request id
 * never holds the separator ({@code RequestIdFilter}).
 *
 * @param requestId the request id, or empty
 * @param traceparent the scheduling span in the W3C form, or empty
 */
record TaskOrigin(String requestId, String traceparent) {

  /** The W3C header and carrier key a trace travels under. */
  static final String TRACEPARENT_HEADER = "traceparent";

  private static final char SEPARATOR = ';';

  /**
   * The request and span of the current thread.
   *
   * @return the origin to store in a new task
   */
  static TaskOrigin current() {
    Map<String, String> carrier = new HashMap<>();
    W3CTraceContextPropagator.getInstance().inject(Context.current(), carrier, Map::put);
    return new TaskOrigin(
        Objects.requireNonNullElse(MDC.get(LogFields.REQUEST_ID), RequestIdTaskData.NO_REQUEST),
        carrier.getOrDefault(TRACEPARENT_HEADER, ""));
  }

  /**
   * Reads a task's origin.
   *
   * @param data the task's data
   * @return its origin, with empty parts where the data has none
   */
  static TaskOrigin of(Object data) {
    if (!(data instanceof RequestIdTaskData withRequest) || withRequest.requestId() == null) {
      return new TaskOrigin(RequestIdTaskData.NO_REQUEST, "");
    }
    String stored = withRequest.requestId();
    int separator = stored.indexOf(SEPARATOR);
    return separator < 0
        ? new TaskOrigin(stored, "")
        : new TaskOrigin(stored.substring(0, separator), stored.substring(separator + 1));
  }

  /** The text to store in task data. */
  @Override
  public String toString() {
    return traceparent.isEmpty() ? requestId : requestId + SEPARATOR + traceparent;
  }
}
