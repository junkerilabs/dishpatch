package dev.manish.dishpatch.shared.jobs;

import com.github.kagkarlsson.scheduler.event.ExecutionChain;
import com.github.kagkarlsson.scheduler.event.ExecutionInterceptor;
import com.github.kagkarlsson.scheduler.task.CompletionHandler;
import com.github.kagkarlsson.scheduler.task.ExecutionContext;
import com.github.kagkarlsson.scheduler.task.TaskInstance;
import dev.manish.dishpatch.shared.logging.LogFields;
import org.slf4j.MDC;

/**
 * Puts the request id stored in a task's data back in the MDC while the task runs.
 *
 * <p>Only data that implements {@link RequestIdTaskData} carries an id; other tasks run without
 * one. The MDC entry is removed when the task returns, because task threads are reused.
 */
final class RequestIdExecutionInterceptor implements ExecutionInterceptor {

  @Override
  public CompletionHandler<?> execute(
      TaskInstance<?> taskInstance, ExecutionContext executionContext, ExecutionChain chain) {
    String requestId = requestIdOf(taskInstance);
    if (requestId == null) {
      return chain.proceed(taskInstance, executionContext);
    }
    MDC.put(LogFields.REQUEST_ID, requestId);
    try {
      return chain.proceed(taskInstance, executionContext);
    } finally {
      MDC.remove(LogFields.REQUEST_ID);
    }
  }

  /**
   * Runs an action, such as logging a task's outcome, with the task's request id in the MDC.
   * Listeners and failure handlers run after {@link #execute} has removed it.
   *
   * @param taskInstance the task the action is about
   * @param action what to run
   */
  static void withRequestIdOf(TaskInstance<?> taskInstance, Runnable action) {
    String requestId = requestIdOf(taskInstance);
    if (requestId == null) {
      action.run();
      return;
    }
    MDC.put(LogFields.REQUEST_ID, requestId);
    try {
      action.run();
    } finally {
      MDC.remove(LogFields.REQUEST_ID);
    }
  }

  /**
   * The request id stored in a task's data.
   *
   * @param taskInstance the task
   * @return the request id, or {@code null} when the data carries none
   */
  private static String requestIdOf(TaskInstance<?> taskInstance) {
    if (taskInstance.getData() instanceof RequestIdTaskData data) {
      String requestId = data.requestId();
      return requestId == null || requestId.isEmpty() ? null : requestId;
    }
    return null;
  }
}
