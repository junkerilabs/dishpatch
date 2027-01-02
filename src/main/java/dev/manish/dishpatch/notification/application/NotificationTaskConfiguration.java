package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.Schedules;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import dev.manish.dishpatch.shared.jobs.TenantJobs;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The notification module's worker tasks (ADR 0013). */
@Configuration(proxyBeanMethods = false)
class NotificationTaskConfiguration {

  /** The recurring task\'s name in {@code scheduled_tasks}. */
  static final String PROGRAM_WATCH = "notification-program-watch";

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
   * Emails a gift card that a guest bought on the website, or its receipt, retried with backoff.
   *
   * @param mailer sends the email
   * @return the task
   */
  @Bean
  OneTimeTask<GiftCardEmailTask> giftCardEmailTask(GiftCardMailer mailer) {
    return Tasks.oneTime(GiftCardEmailTask.TASK)
        .onFailure(SideEffectRetries.<GiftCardEmailTask>retryThenKeep())
        .execute((instance, context) -> mailer.send(instance.getData()));
  }

  /**
   * Records that the guest of an order wants offers by email, tried again when two orders of a new
   * guest arrive at once.
   *
   * @param consents keeps the choices
   * @return the task
   */
  @Bean
  OneTimeTask<OfferConsentTask> offerConsentTask(OfferConsents consents) {
    return Tasks.oneTime(OfferConsentTask.TASK)
        .onFailure(SideEffectRetries.<OfferConsentTask>retryThenKeep())
        .execute((instance, context) -> consents.agreedWith(instance.getData().orderId()));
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

  /**
   * Tells an owner that a paired program stopped, retried with backoff while mail cannot be sent.
   *
   * @param mailer does the work
   * @return the task
   */
  @Bean
  OneTimeTask<ProgramStoppedTask> programStoppedTask(ProgramStoppedMailer mailer) {
    return Tasks.oneTime(ProgramStoppedTask.TASK)
        .onFailure(SideEffectRetries.<ProgramStoppedTask>retryThenKeep())
        .execute((instance, context) -> mailer.send(instance.getData()));
  }

  /**
   * Looks for paired programs that stopped, on one instance.
   *
   * @param tenants runs the look per restaurant
   * @param warnings finds them and has the owners told
   * @return the task the db-scheduler starter registers
   */
  @Bean
  RecurringTask<Void> programWatchTask(TenantJobs tenants, ProgramWarnings warnings) {
    return Tasks.recurring(PROGRAM_WATCH, Schedules.fixedDelay(Duration.ofMinutes(2)))
        .execute((instance, context) ->
            tenants.forEachActiveTenant(
                PROGRAM_WATCH, tenantId -> warnings.tellOwners(context.getSchedulerClient())));
  }
}
