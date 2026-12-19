package dev.manish.dishpatch.shared.jobs;

import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.util.UUID;

/**
 * Task data for work done for one tenant.
 *
 * <p>While such a task runs, {@link TaskContextInterceptor} binds its tenant to {@link
 * TenantContext}, so the task reads and writes only that tenant's rows and its log lines carry
 * {@code tenantId}. A task whose data has no tenant is refused. Build the data with {@link
 * #currentTenantId()} inside the request or job that schedules the task:
 *
 * <pre>{@code
 * record OrderConfirmation(UUID orderId, UUID tenantId, String requestId)
 *     implements TenantTaskData, RequestIdTaskData {}
 *
 * new OrderConfirmation(
 *     orderId, TenantTaskData.currentTenantId(), RequestIdTaskData.currentRequestId())
 * }</pre>
 */
public interface TenantTaskData {

  /**
   * The tenant the task works for.
   *
   * @return the tenant id; never {@code null} in data built with {@link #currentTenantId()}
   */
  UUID tenantId();

  /**
   * The tenant of the current thread, to store in new task data.
   *
   * @return the bound tenant id
   * @throws IllegalStateException when no tenant is bound, so the scheduling transaction fails
   *     instead of storing a task with no tenant
   */
  static UUID currentTenantId() {
    return TenantContext.require();
  }
}
