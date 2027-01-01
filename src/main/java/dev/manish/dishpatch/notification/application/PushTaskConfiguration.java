package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the messages to phones, sent and retried by the worker as the order emails are. */
@Configuration(proxyBeanMethods = false)
class PushTaskConfiguration {

  /** When the push service says it knows what became of a message. */
  static final Duration RECEIPT_DELAY = Duration.ofMinutes(15);

  /**
   * Tells phones about one thing that happened, retried with backoff until it is old news.
   *
   * @param messages builds and sends the messages
   * @param clock the time source
   * @return the task
   */
  @Bean
  OneTimeTask<PushTask> pushTask(PushMessages messages, Clock clock) {
    return Tasks.oneTime(PushTask.TASK)
        .onFailure(SideEffectRetries.<PushTask>retryThenKeep())
        .execute((instance, context) -> {
          PushTask task = instance.getData();
          Map<String, UUID> receipts = messages.send(task);
          if (!receipts.isEmpty()) {
            // The client comes from the run: a task bean cannot ask for it, since the scheduler is
            // built from the task beans.
            context
                .getSchedulerClient()
                .scheduleIfNotExists(
                    PushReceiptTask.TASK
                        .instance(instance.getId())
                        .data(new PushReceiptTask(receipts, task.tenantId(), task.requestId()))
                        .scheduledTo(clock.instant().plus(RECEIPT_DELAY)));
          }
        });
  }

  /**
   * Forgets the phones that no longer have the app, retried with backoff.
   *
   * @param messages asks what became of the messages
   * @return the task
   */
  @Bean
  OneTimeTask<PushReceiptTask> pushReceiptTask(PushMessages messages) {
    return Tasks.oneTime(PushReceiptTask.TASK)
        .onFailure(SideEffectRetries.<PushReceiptTask>retryThenKeep())
        .execute((instance, context) -> messages.checkReceipts(instance.getData().phones()));
  }
}
