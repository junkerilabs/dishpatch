package dev.manish.dishpatch.order.application;

import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import dev.manish.dishpatch.shared.jobs.TenantJobs;
import java.time.ZoneOffset;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The tasks that keep the daily sales summaries (KAN-186, ADR 0013). */
@Configuration(proxyBeanMethods = false)
class SalesDayConfiguration {

  /** The recurring task's name in {@code scheduled_tasks}. */
  static final String NIGHTLY = "sales-days-nightly";

  /**
   * Adds up a day again after one of its orders changed, retried with backoff.
   *
   * @param days does the work
   * @return the task
   */
  @Bean
  OneTimeTask<SalesDayTask> salesDayTask(SalesDays days) {
    return Tasks.oneTime(SalesDayTask.TASK)
        .onFailure(SideEffectRetries.<SalesDayTask>retryThenKeep())
        .execute((instance, context) ->
            days.addUp(instance.getData().locationId(), instance.getData().day()));
  }

  /**
   * Repairs every active restaurant's summaries at 11:00 UTC, when the day before is over from the
   * Atlantic to Hawaii. db-scheduler runs it on one instance.
   *
   * @param tenants runs the repair per tenant
   * @param days does the work
   * @return the task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> salesDaysNightlyTask(TenantJobs tenants, SalesDays days) {
    return Tasks.recurring(NIGHTLY, Schedules.cron("0 0 11 * * *", ZoneOffset.UTC))
        .execute(
            (instance, context) -> tenants.forEachActiveTenant(NIGHTLY, tenantId -> days.repair()));
  }
}
