package dev.manish.dishpatch.payment.application;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.DisabledSchedule;
import com.github.kagkarlsson.scheduler.task.schedule.Schedule;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import dev.manish.dishpatch.shared.jobs.TenantJobs;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Schedules the registration of storefront host names added after a location connected to Stripe,
 * for each active restaurant in turn. Its first run also catches up the hosts added before it
 * existed.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PaymentDomainProperties.class)
public class PaymentDomainJob {

  /** The task's name in {@code scheduled_tasks}. */
  public static final String TASK_NAME = "payment-domains";

  /**
   * The recurring task.
   *
   * @param tenants runs the registration per tenant
   * @param domains registers what is missing
   * @param properties how often it runs, and whether it runs at all
   * @return the task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> paymentDomainsTask(
      TenantJobs tenants, PaymentDomainRegistration domains, PaymentDomainProperties properties) {
    Schedule schedule =
        properties.enabled() ? Schedules.fixedDelay(properties.interval()) : new DisabledSchedule();
    return Tasks.recurring(TASK_NAME, schedule)
        .execute((instance, context) ->
            tenants.forEachActiveTenant(TASK_NAME, tenantId -> domains.registerMissing()));
  }
}
