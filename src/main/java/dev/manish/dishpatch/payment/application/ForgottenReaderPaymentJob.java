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
 * Schedules the job that ends payments which a card reader was asked for and nobody finished
 * (KAN-374), for each active restaurant in turn.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ReaderPaymentProperties.class)
public class ForgottenReaderPaymentJob {

  /** The task's name in {@code scheduled_tasks}. */
  public static final String TASK_NAME = "forgotten-reader-payments";

  /**
   * The recurring task.
   *
   * @param tenants runs it per tenant
   * @param payments ends the payments
   * @param properties how often it runs, and whether it runs at all
   * @return the task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> forgottenReaderPaymentsTask(
      TenantJobs tenants, ReaderPayments payments, ReaderPaymentProperties properties) {
    Schedule schedule =
        properties.enabled() ? Schedules.fixedDelay(properties.interval()) : new DisabledSchedule();
    return Tasks.recurring(TASK_NAME, schedule)
        .execute((instance, context) ->
            tenants.forEachActiveTenant(TASK_NAME, tenantId -> payments.endForgotten()));
  }
}
