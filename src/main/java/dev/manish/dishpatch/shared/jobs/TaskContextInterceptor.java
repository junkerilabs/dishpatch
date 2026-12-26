package dev.manish.dishpatch.shared.jobs;

import com.github.kagkarlsson.scheduler.event.ExecutionChain;
import com.github.kagkarlsson.scheduler.event.ExecutionInterceptor;
import com.github.kagkarlsson.scheduler.task.CompletionHandler;
import com.github.kagkarlsson.scheduler.task.ExecutionContext;
import com.github.kagkarlsson.scheduler.task.TaskInstance;
import dev.manish.dishpatch.shared.logging.LogFields;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.transport.ReceiverContext;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.MDC;

/**
 * Restores, while a task runs, the request id, the trace and the tenant stored in the task's data.
 *
 * <p>Every run is a span named after its task (KAN-187). Data that implements {@link
 * RequestIdTaskData} makes it part of the trace of the request that scheduled the task, and puts
 * that request's id in the MDC; other runs start a trace of their own. Data that implements {@link
 * TenantTaskData} binds its tenant to {@link TenantContext}; such data without a tenant is refused,
 * so the task fails instead of running for no tenant. Other tasks run with neither. Both are
 * removed when the task returns, because task threads are reused.
 */
final class TaskContextInterceptor implements ExecutionInterceptor {

  /** The observation of one task run. Its timer is switched off: db-scheduler's own does that. */
  static final String TASK_OBSERVATION = "dishpatch.tasks";

  private final ObservationRegistry observations;

  /**
   * Creates the interceptor.
   *
   * @param observations records a span for each task run
   */
  TaskContextInterceptor(ObservationRegistry observations) {
    this.observations = observations;
  }

  @Override
  public CompletionHandler<?> execute(
      TaskInstance<?> taskInstance, ExecutionContext executionContext, ExecutionChain chain) {
    if (taskInstance.getData() instanceof TenantTaskData data && data.tenantId() == null) {
      throw new IllegalStateException(
          "Task "
              + taskInstance.getTaskName()
              + " instance "
              + taskInstance.getId()
              + " has no tenant id; schedule tenant tasks inside a tenant scope");
    }
    return inContextOf(
        taskInstance,
        () -> span(taskInstance).observe(() -> chain.proceed(taskInstance, executionContext)));
  }

  /** The run's span, whose parent is the span that scheduled the task when its data names one. */
  private Observation span(TaskInstance<?> taskInstance) {
    String traceparent = TaskOrigin.of(taskInstance.getData()).traceparent();
    ReceiverContext<Map<String, String>> origin = new ReceiverContext<>(Map::get);
    origin.setCarrier(
        traceparent.isEmpty() ? Map.of() : Map.of(TaskOrigin.TRACEPARENT_HEADER, traceparent));
    return Observation.createNotStarted(TASK_OBSERVATION, () -> origin, observations)
        .contextualName("task %s".formatted(taskInstance.getTaskName()))
        .lowCardinalityKeyValue("task", taskInstance.getTaskName());
  }

  /**
   * Runs an action, such as logging a task's outcome, with the task's request id and tenant in
   * place. Listeners and failure handlers run after {@link #execute} has removed them.
   *
   * @param taskInstance the task the action is about
   * @param action what to run
   */
  static void withContextOf(TaskInstance<?> taskInstance, Runnable action) {
    inContextOf(
        taskInstance,
        () -> {
          action.run();
          return null;
        });
  }

  // The tenant scope is only closed, never read, which javac's "try" lint reports.
  @SuppressWarnings("try")
  private static <T> T inContextOf(TaskInstance<?> taskInstance, Supplier<T> action) {
    Object data = taskInstance.getData();
    String requestId = TaskOrigin.of(data).requestId();
    UUID tenantId = data instanceof TenantTaskData withTenant ? withTenant.tenantId() : null;
    if (!requestId.isEmpty()) {
      MDC.put(LogFields.REQUEST_ID, requestId);
    }
    try (TenantContext.Scope scope = tenantId == null ? () -> {} : TenantContext.open(tenantId)) {
      return action.get();
    } finally {
      if (!requestId.isEmpty()) {
        MDC.remove(LogFields.REQUEST_ID);
      }
    }
  }
}
