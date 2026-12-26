package dev.manish.dishpatch.shared.jobs;

/**
 * Task data that carries the id of the request that scheduled the task.
 *
 * <p>While such a task runs, {@link TaskContextInterceptor} puts the id back in the MDC as {@code
 * requestId}, so the task's log lines join the request that started it, and the run becomes part of
 * that request's trace (KAN-187). Build the data with {@link #currentRequestId()} inside the
 * request:
 *
 * <pre>{@code
 * record OrderConfirmation(UUID orderId, String requestId) implements RequestIdTaskData {}
 *
 * schedulerClient.scheduleIfNotExists(
 *     TASK.instance(orderId.toString())
 *         .data(new OrderConfirmation(orderId, RequestIdTaskData.currentRequestId()))
 *         .scheduledTo(Instant.now()));
 * }</pre>
 */
public interface RequestIdTaskData {

  /** The request id of a task that was not scheduled from a request. */
  String NO_REQUEST = "";

  /**
   * The request that scheduled the task, as {@link #currentRequestId()} wrote it: the request id,
   * and after a semicolon the W3C {@code traceparent} of the span that scheduled it. Read it
   * through {@link TaskOrigin}.
   *
   * @return the stored text, or {@link #NO_REQUEST} when the task was not scheduled from a request
   */
  String requestId();

  /**
   * The request and the trace of the current thread, to store in new task data.
   *
   * @return the request id in the MDC and the current span, or {@link #NO_REQUEST} outside both
   */
  static String currentRequestId() {
    return TaskOrigin.current().toString();
  }
}
