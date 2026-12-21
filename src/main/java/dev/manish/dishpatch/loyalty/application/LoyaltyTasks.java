package dev.manish.dishpatch.loyalty.application;

import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Loyalty's background tasks. A task depends only on the service it runs, never on {@code
 * SchedulerClient}, because db-scheduler builds its scheduler from the task beans.
 */
@Configuration(proxyBeanMethods = false)
public class LoyaltyTasks {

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
}
