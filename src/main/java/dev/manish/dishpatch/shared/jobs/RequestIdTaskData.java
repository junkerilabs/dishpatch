package dev.manish.dishpatch.shared.jobs;

import dev.manish.dishpatch.shared.logging.LogFields;
import java.util.Objects;
import org.slf4j.MDC;

/**
 * Task data that carries the id of the request that scheduled the task.
 *
 * <p>While such a task runs, {@link RequestIdExecutionInterceptor} puts the id back in the MDC as
 * {@code requestId}, so the task's log lines join the request that started it. Build the data with
 * {@link #currentRequestId()} inside the request:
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
   * The id of the request that scheduled the task.
   *
   * @return the request id, or {@link #NO_REQUEST} when the task was not scheduled from a request
   */
  String requestId();

  /**
   * The request id of the current thread, to store in new task data.
   *
   * @return the request id in the MDC, or {@link #NO_REQUEST} outside a request
   */
  static String currentRequestId() {
    return Objects.requireNonNullElse(MDC.get(LogFields.REQUEST_ID), NO_REQUEST);
  }
}
