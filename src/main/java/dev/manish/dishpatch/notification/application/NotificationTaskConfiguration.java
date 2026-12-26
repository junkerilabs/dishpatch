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
   * Tells an owner about a new dispute, retried with backoff while mail cannot be sent.
   *
   * @param mailer does the work
   * @return the task
   */
  @Bean
  OneTimeTask<DisputeAlertTask> disputeAlertTask(DisputeAlertMailer mailer) {
    return Tasks.oneTime(DisputeAlertTask.TASK)
        .onFailure(SideEffectRetries.<DisputeAlertTask>retryThenKeep())
        .execute((instance, context) -> mailer.send(instance.getData()));
  }

  /**
   * Tells an owner that a monthly plan stops turning the service fee off, retried with backoff
   * while mail cannot be sent.
   *
   * @param mailer does the work
   * @return the task
   */
  @Bean
  OneTimeTask<FeeWaiverAlertTask> feeWaiverAlertTask(FeeWaiverAlertMailer mailer) {
    return Tasks.oneTime(FeeWaiverAlertTask.TASK)
        .onFailure(SideEffectRetries.<FeeWaiverAlertTask>retryThenKeep())
        .execute((instance, context) -> mailer.send(instance.getData()));
  }

  /**
   * Sends one email about a reservation, retried with backoff.
   *
   * @param mailer builds and sends it
   * @return the task
   */
  @Bean
  OneTimeTask<ReservationEmailTask> reservationEmailTask(ReservationMailer mailer) {
    return Tasks.oneTime(ReservationEmailTask.TASK)
        .onFailure(SideEffectRetries.<ReservationEmailTask>retryThenKeep())
        .execute((instance, context) -> mailer.send(instance.getData()));
  }

  /**
   * Sends one email about a catering inquiry, retried with backoff.
   *
   * @param mailer builds and sends it
   * @return the task
   */
  @Bean
  OneTimeTask<CateringInquiryEmailTask> cateringInquiryEmailTask(CateringInquiryMailer mailer) {
    return Tasks.oneTime(CateringInquiryEmailTask.TASK)
        .onFailure(SideEffectRetries.<CateringInquiryEmailTask>retryThenKeep())
        .execute((instance, context) -> mailer.send(instance.getData()));
  }

  /**
   * Sends one email about a guest's message, retried with backoff.
   *
   * @param mailer builds and sends it
   * @return the task
   */
  @Bean
  OneTimeTask<ContactMessageEmailTask> contactMessageEmailTask(ContactMessageMailer mailer) {
    return Tasks.oneTime(ContactMessageEmailTask.TASK)
        .onFailure(SideEffectRetries.<ContactMessageEmailTask>retryThenKeep())
        .execute((instance, context) -> mailer.send(instance.getData()));
  }

  /**
   * Emails one operator about a restaurant's design request, retried with backoff.
   *
   * @param mailer sends the email
   * @return the task
   */
  @Bean
  OneTimeTask<DesignRequestAlertTask> designRequestAlertTask(DesignRequestAlertMailer mailer) {
    return Tasks.oneTime(DesignRequestAlertTask.TASK)
        .onFailure(SideEffectRetries.<DesignRequestAlertTask>retryThenKeep())
        .execute((instance, context) -> mailer.send(instance.getData()));
  }
}
