package dev.manish.dishpatch.shared.jobs;

import com.github.kagkarlsson.scheduler.event.ExecutionChain;
import com.github.kagkarlsson.scheduler.event.ExecutionInterceptor;
import com.github.kagkarlsson.scheduler.task.CompletionHandler;
import com.github.kagkarlsson.scheduler.task.ExecutionContext;
import com.github.kagkarlsson.scheduler.task.TaskInstance;
import dev.manish.dishpatch.shared.logging.LogFields;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.MDC;

/**
 * Restores, while a task runs, the request id and the tenant stored in the task's data.
 *
 * <p>Data that implements {@link RequestIdTaskData} puts its request id in the MDC. Data that
 * implements {@link TenantTaskData} binds its tenant to {@link TenantContext}; such data without a
 * tenant is refused, so the task fails instead of running for no tenant. Other tasks run with
 * neither. Both are removed when the task returns, because task threads are reused.
 */
final class TaskContextInterceptor implements ExecutionInterceptor {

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
    return inContextOf(taskInstance, () -> chain.proceed(taskInstance, executionContext));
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
    String requestId =
        data instanceof RequestIdTaskData withRequest && !isNullOrEmpty(withRequest.requestId())
            ? withRequest.requestId()
            : null;
    UUID tenantId = data instanceof TenantTaskData withTenant ? withTenant.tenantId() : null;
    if (requestId != null) {
      MDC.put(LogFields.REQUEST_ID, requestId);
    }
    try (TenantContext.Scope scope = tenantId == null ? () -> {} : TenantContext.open(tenantId)) {
      return action.get();
    } finally {
      if (requestId != null) {
        MDC.remove(LogFields.REQUEST_ID);
      }
    }
  }

  private static boolean isNullOrEmpty(String value) {
    return value == null || value.isEmpty();
  }
}
