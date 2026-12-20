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
   * Processes a stored Stripe event, retried with backoff.
   *
   * @param processor does the work
   * @return the task
   */
  @Bean
  OneTimeTask<StripeEventTask> stripeEventTask(StripeEventProcessor processor) {
    return Tasks.oneTime(StripeEventTask.TASK)
        .onFailure(SideEffectRetries.<StripeEventTask>retryThenKeep())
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
}
