package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The notification module's worker tasks (ADR 0013). */
@Configuration(proxyBeanMethods = false)
class NotificationTaskConfiguration {

  /**
   * Tells an owner that a location stopped taking card payments, retried with backoff while mail
   * cannot be sent.
   *
   * @param mailer does the work
   * @return the task
   */
  @Bean
  OneTimeTask<PaymentAccountAlertTask> paymentAccountAlertTask(PaymentAccountAlertMailer mailer) {
    return Tasks.oneTime(PaymentAccountAlertTask.TASK)
        .onFailure(SideEffectRetries.<PaymentAccountAlertTask>retryThenKeep())
        .execute((instance, context) -> mailer.send(instance.getData()));
  }

  /**
   * Emails a guest about their reservation, retried with backoff.
   *
   * @param mailer builds and sends it
   * @return the task
   */
  @Bean
  OneTimeTask<ReservationEmailTask> reservationEmailTask(ReservationMailer mailer) {
    return Tasks.oneTime(ReservationEmailTask.TASK)
        .onFailure(SideEffectRetries.<ReservationEmailTask>retryThenKeep())
        .execute((instance, context) ->
            mailer.send(instance.getData().reservationId(), instance.getData().email()));
  }
}
