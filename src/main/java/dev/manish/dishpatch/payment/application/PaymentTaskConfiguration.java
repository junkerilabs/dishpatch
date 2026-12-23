package dev.manish.dishpatch.payment.application;

import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The payment module's worker tasks (ADR 0013). */
@Configuration(proxyBeanMethods = false)
class PaymentTaskConfiguration {

  /**
   * Processes a stored Stripe event, retried with backoff. An event its task gives up on is
   * counted, so an alert can fire (KAN-255).
   *
   * @param processor does the work
   * @return the task
   */
  @Bean
  OneTimeTask<StripeEventTask> stripeEventTask(StripeEventProcessor processor) {
    return Tasks.oneTime(StripeEventTask.TASK)
        .onFailure(SideEffectRetries.<StripeEventTask>retryThenKeep(complete -> processor.gaveUp()))
        .execute((instance, context) -> processor.process(instance.getData().eventId()));
  }

  /**
   * Sends a pending refund to Stripe, retried with backoff.
   *
   * @param submission does the work
   * @return the task
   */
  @Bean
  OneTimeTask<RefundSubmitTask> refundSubmitTask(RefundSubmission submission) {
    return Tasks.oneTime(RefundSubmitTask.TASK)
        .onFailure(SideEffectRetries.<RefundSubmitTask>retryThenKeep())
        .execute((instance, context) -> submission.submit(instance.getData().refundId()));
  }

  /**
   * Ends a cancelled order's card payment, retried with backoff while Stripe does not answer.
   *
   * @param payments does the work
   * @return the task
   */
  @Bean
  OneTimeTask<CancelledOrderTask> cancelledOrderTask(CancelledOrderPayments payments) {
    return Tasks.oneTime(CancelledOrderTask.TASK)
        .onFailure(SideEffectRetries.<CancelledOrderTask>retryThenKeep())
        .execute((instance, context) -> payments.settle(instance.getData().orderId()));
  }
}
