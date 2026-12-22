package dev.manish.dishpatch.identity.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.identity.OperatorAlertMail;
import dev.manish.dishpatch.identity.application.OperatorSecurityAlerts.OperatorAlert;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the operator security alerts (KAN-243). The email task depends only on {@link
 * OperatorAlertEmails} and {@link OperatorAlertMail}, never on {@link SchedulerClient}, because
 * db-scheduler builds its scheduler from the task beans.
 */
@Configuration(proxyBeanMethods = false)
public class OperatorSecurityAlertConfiguration {

  private static final Clock CLOCK = Clock.systemUTC();

  /**
   * Logs the alerts and schedules their emails.
   *
   * @param scheduler db-scheduler's client
   * @param operators the operator table
   * @return the event listener
   */
  @Bean
  OperatorSecurityAlerts operatorSecurityAlerts(
      SchedulerClient scheduler, OperatorRepository operators) {
    return new OperatorSecurityAlerts(scheduler, operators, CLOCK);
  }

  /**
   * Builds the alert emails when their tasks run.
   *
   * @param operators the operator table
   * @return the builder
   */
  @Bean
  OperatorAlertEmails operatorAlertEmails(OperatorRepository operators) {
    return new OperatorAlertEmails(operators);
  }

  /**
   * Emails one operator about one alert, retried with backoff.
   *
   * @param emails builds the email
   * @param mail sends it
   * @return the task
   */
  @Bean
  OneTimeTask<OperatorAlert> operatorSecurityAlertEmailTask(
      OperatorAlertEmails emails, OperatorAlertMail mail) {
    return Tasks.oneTime(OperatorSecurityAlerts.TASK)
        .onFailure(SideEffectRetries.<OperatorAlert>retryThenKeep())
        .execute((instance, context) ->
            emails.build(instance.getData()).ifPresent(mail::sendSecurityAlert));
  }
}
