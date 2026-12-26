package dev.manish.dishpatch.delivery.application;

import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import dev.manish.dishpatch.shared.jobs.SideEffectRetries;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The delivery module's tasks (ADR 0013), each retried with backoff while DoorDash is down. */
@Configuration(proxyBeanMethods = false)
class DeliveryTasks {

  /**
   * Books an order's delivery. When the retries run out, staff are told to look at DoorDash.
   *
   * @param dispatch does the work
   * @return the task
   */
  @Bean
  OneTimeTask<DeliveryTask> deliveryDispatchTask(DeliveryDispatch dispatch) {
    return Tasks.oneTime(DeliveryTask.DISPATCH)
        .onFailure(
            SideEffectRetries.<DeliveryTask>retryThenKeep(complete ->
                dispatch.gaveUp(
                    ((DeliveryTask) complete.getExecution().taskInstance.getData()).subjectId())))
        .execute((instance, context) -> dispatch.dispatch(instance.getData().subjectId()));
  }

  /**
   * Cancels a cancelled order's delivery.
   *
   * @param cancellation does the work
   * @return the task
   */
  @Bean
  OneTimeTask<DeliveryTask> deliveryCancelTask(DeliveryCancellation cancellation) {
    return Tasks.oneTime(DeliveryTask.CANCEL)
        .onFailure(SideEffectRetries.<DeliveryTask>retryThenKeep())
        .execute((instance, context) -> cancellation.cancel(instance.getData().subjectId()));
  }

  /**
   * Brings a delivery up to date after a webhook.
   *
   * @param updates does the work
   * @return the task
   */
  @Bean
  OneTimeTask<DeliveryTask> deliveryRefreshTask(DeliveryUpdates updates) {
    return Tasks.oneTime(DeliveryTask.REFRESH)
        .onFailure(SideEffectRetries.<DeliveryTask>retryThenKeep())
        .execute((instance, context) -> updates.refresh(instance.getData().subjectId()));
  }
}
