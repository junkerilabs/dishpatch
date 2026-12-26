package dev.manish.dishpatch.location.application;

import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The task that ends fee waivers (ADR 0013). */
@Configuration(proxyBeanMethods = false)
class FeeWaiverConfiguration {

  /**
   * Ends a location's fee waiver at the end of its paid period, retried with backoff.
   *
   * @param waivers does the work
   * @return the task
   */
  @Bean
  OneTimeTask<FeeWaiverEndTask> feeWaiverEndTask(FeeWaivers waivers) {
    return Tasks.oneTime(FeeWaiverEndTask.TASK)
        .onFailure(SideEffectRetries.<FeeWaiverEndTask>retryThenKeep())
        .execute((instance, context) ->
            waivers.endIfOver(instance.getData().locationId(), instance.getData().paidThrough()));
  }
}
