package dev.manish.dishpatch.platform.application;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.DisabledSchedule;
import com.github.kagkarlsson.scheduler.task.schedule.Schedule;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Schedules {@link TenantDomains#checkAgain}, on one instance at a time. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(DomainCheckProperties.class)
public class DomainCheckJob {

  /** The task's name in {@code scheduled_tasks}. */
  public static final String TASK_NAME = "platform-domain-check";

  /**
   * The recurring task.
   *
   * @param domains looks the records up
   * @param properties how often, and how long a record may be gone
   * @return the recurring task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> domainCheckTask(TenantDomains domains, DomainCheckProperties properties) {
    Schedule schedule =
        properties.enabled() ? Schedules.fixedDelay(properties.interval()) : new DisabledSchedule();
    return Tasks.recurring(TASK_NAME, schedule)
        .execute((instance, context) -> domains.checkAgain(properties.grace()));
  }
}
