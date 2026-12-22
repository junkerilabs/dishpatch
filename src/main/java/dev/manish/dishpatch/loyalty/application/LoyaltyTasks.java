package dev.manish.dishpatch.loyalty.application;

import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import dev.manish.dishpatch.shared.jobs.TenantJobs;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Loyalty's background tasks. A task depends only on the service it runs, never on {@code
 * SchedulerClient}, because db-scheduler builds its scheduler from the task beans.
 */
@Configuration(proxyBeanMethods = false)
public class LoyaltyTasks {

  /** The recurring task's name in {@code scheduled_tasks}. */
  public static final String NIGHTLY = "loyalty-nightly";

  /**
   * Refreshes every member's tier after the tiers or the tier settings change. A run that throws,
   * for example when the database is briefly down, is retried with backoff and then kept.
   *
   * @param refresh works out the tiers
   * @return the task
   */
  @Bean
  OneTimeTask<RetierTask> retierTask(TierRefresh refresh) {
    return Tasks.oneTime(RetierTask.TASK)
        .onFailure(SideEffectRetries.<RetierTask>retryThenKeep())
        .execute((instance, context) -> refresh.refreshAll());
  }

  /**
   * Every night at 10:00 UTC, schedules one nightly run per active tenant (KAN-132). Each tenant's
   * run is a task of its own, so one tenant's failure is retried without running the others again.
   * db-scheduler runs this on one instance.
   *
   * @param tenants runs the scheduling once per active tenant
   * @param clock the day of the run
   * @return the recurring task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> loyaltyNightlyTask(TenantJobs tenants, Clock clock) {
    return Tasks.recurring(NIGHTLY, Schedules.cron("0 0 10 * * *", ZoneOffset.UTC))
        .execute((instance, context) -> {
          Instant now = clock.instant();
          LocalDate day = LocalDate.ofInstant(now, ZoneOffset.UTC);
          tenants.forEachActiveTenant(
              NIGHTLY,
              tenantId -> {
                NightlyTask task = new NightlyTask(tenantId, day);
                context
                    .getSchedulerClient()
                    .scheduleIfNotExists(
                        NightlyTask.TASK.instance(task.instanceId()).data(task).scheduledTo(now));
              });
        });
  }

  /**
   * One tenant's nightly run. A run that fails, for example when some members could not be changed,
   * is retried with backoff and then kept; a repeated run changes nothing twice.
   *
   * @param nightly the nightly work
   * @return the task
   */
  @Bean
  OneTimeTask<NightlyTask> loyaltyNightlyTenantTask(LoyaltyNightly nightly) {
    return Tasks.oneTime(NightlyTask.TASK)
        .onFailure(SideEffectRetries.<NightlyTask>retryThenKeep())
        .execute((instance, context) -> nightly.run(instance.getData().day()));
  }
}
