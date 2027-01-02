package dev.manish.dishpatch.marketing.application;

import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import dev.manish.dishpatch.shared.jobs.TenantJobs;
import java.time.ZoneOffset;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The marketing module's worker tasks (ADR 0013, KAN-515). */
@Configuration(proxyBeanMethods = false)
class MarketingTaskConfiguration {

  /** The recurring task's name in {@code scheduled_tasks}. */
  static final String PLAN = "marketing-automatic-email-plan";

  /**
   * Picks each restaurant's guests once a morning by its own clock. It looks every quarter of an
   * hour, because restaurants have different mornings.
   *
   * @param tenants runs the work for one restaurant at a time
   * @param planner picks the guests
   * @return the task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> automaticEmailPlanTask(TenantJobs tenants, EmailPlanner planner) {
    return Tasks.recurring(PLAN, Schedules.cron("0 */15 * * * *", ZoneOffset.UTC))
        .execute((instance, context) ->
            tenants.forEachActiveTenant(
                PLAN, tenantId -> planner.planToday(context.getSchedulerClient())));
  }

  /**
   * Sends one planned email, retried with backoff.
   *
   * @param sending sends it
   * @return the task
   */
  @Bean
  OneTimeTask<AutomaticEmailTask> automaticEmailTask(EmailSending sending) {
    return Tasks.oneTime(AutomaticEmailTask.SEND)
        .onFailure(SideEffectRetries.<AutomaticEmailTask>retryThenKeep())
        .execute((instance, context) -> sending.send(instance.getData().sendId()));
  }

  /**
   * Reminds one guest of a code that ends soon, retried with backoff.
   *
   * @param sending sends the reminder
   * @return the task
   */
  @Bean
  OneTimeTask<AutomaticEmailTask> offerReminderTask(EmailSending sending) {
    return Tasks.oneTime(AutomaticEmailTask.REMIND)
        .onFailure(SideEffectRetries.<AutomaticEmailTask>retryThenKeep())
        .execute((instance, context) -> sending.remind(instance.getData().sendId()));
  }
}
