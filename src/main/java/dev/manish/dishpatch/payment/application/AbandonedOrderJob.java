package dev.manish.dishpatch.payment.application;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import dev.manish.dishpatch.shared.jobs.TenantJobs;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Schedules the abandoned order sweep (KAN-108). db-scheduler runs it on one instance at a time,
 * for each active restaurant in turn.
 */
@Configuration(proxyBeanMethods = false)
public class AbandonedOrderJob {

  /** The task's name in {@code scheduled_tasks}. */
  public static final String TASK_NAME = "abandoned-orders";

  /**
   * The recurring task.
   *
   * @param tenants runs the sweep per tenant
   * @param sweep closes abandoned orders
   * @param properties how often it runs
   * @return the task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> abandonedOrdersTask(
      TenantJobs tenants, AbandonedOrderSweep sweep, AbandonedOrderProperties properties) {
    return Tasks.recurring(TASK_NAME, Schedules.fixedDelay(properties.interval()))
        .execute((instance, context) ->
            tenants.forEachActiveTenant(TASK_NAME, tenantId -> sweep.sweep()));
  }
}
