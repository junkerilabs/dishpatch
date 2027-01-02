package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the order emails (KAN-105). The task depends only on the mailer, never on db-scheduler's
 * client, because db-scheduler builds its scheduler from the task beans.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(OrderEmailProperties.class)
class OrderEmailConfiguration {

  /**
   * Sends an order's confirmation, retried with backoff.
   *
   * @param mailer builds and sends it
   * @return the task
   */
  @Bean
  OneTimeTask<OrderConfirmationTask> orderConfirmationTask(OrderConfirmationMailer mailer) {
    return Tasks.oneTime(OrderConfirmationTask.TASK)
        .onFailure(SideEffectRetries.<OrderConfirmationTask>retryThenKeep())
        .execute((instance, context) -> mailer.send(instance.getData().orderId()));
  }

  /**
   * Sends an order's confirmation again for staff, retried with backoff.
   *
   * @param mailer builds and sends it
   * @return the task
   */
  @Bean
  OneTimeTask<OrderConfirmationTask> orderReceiptTask(OrderConfirmationMailer mailer) {
    return Tasks.oneTime(OrderConfirmationTask.RECEIPT)
        .onFailure(SideEffectRetries.<OrderConfirmationTask>retryThenKeep())
        .execute((instance, context) -> mailer.sendReceipt(instance.getData().orderId()));
  }

  /**
   * Sends an order status update, retried with backoff.
   *
   * @param mailer builds and sends it
   * @param refunds builds and sends a cancellation that came with a refund
   * @return the task
   */
  @Bean
  OneTimeTask<OrderStatusEmailTask> orderStatusEmailTask(
      OrderStatusMailer mailer, OrderRefundMailer refunds) {
    return Tasks.oneTime(OrderStatusEmailTask.TASK)
        .onFailure(SideEffectRetries.<OrderStatusEmailTask>retryThenKeep())
        .execute((instance, context) -> {
          OrderStatusEmailTask task = instance.getData();
          if (task.refundId() == null) {
            mailer.send(task.orderId(), task.status());
          } else {
            refunds.send(task.orderId(), task.refundId(), true);
          }
        });
  }

  /**
   * Tells a guest about a refund, retried with backoff.
   *
   * @param mailer builds and sends it
   * @return the task
   */
  @Bean
  OneTimeTask<OrderRefundEmailTask> orderRefundEmailTask(OrderRefundMailer mailer) {
    return Tasks.oneTime(OrderRefundEmailTask.TASK)
        .onFailure(SideEffectRetries.<OrderRefundEmailTask>retryThenKeep())
        .execute((instance, context) ->
            mailer.send(
                instance.getData().orderId(),
                instance.getData().refundId(),
                instance.getData().cancelled()));
  }

  /**
   * Sends an email about the time of an order for later, retried with backoff.
   *
   * @param mailer builds and sends it
   * @return the task
   */
  @Bean
  OneTimeTask<OrderTimeEmailTask> orderTimeEmailTask(OrderStatusMailer mailer) {
    return Tasks.oneTime(OrderTimeEmailTask.TASK)
        .onFailure(SideEffectRetries.<OrderTimeEmailTask>retryThenKeep())
        .execute((instance, context) -> mailer.sendTime(instance.getData()));
  }
}
