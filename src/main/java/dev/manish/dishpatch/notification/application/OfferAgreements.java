package dev.manish.dishpatch.notification.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.order.OffersAgreed;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import java.time.Clock;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Schedules what a box ticked at checkout means, in the transaction that places the order. */
@Component
class OfferAgreements {

  private final SchedulerClient scheduler;
  private final Clock clock;

  /**
   * Creates the listener.
   *
   * @param scheduler runs the task in the background
   * @param clock the time source
   */
  OfferAgreements(SchedulerClient scheduler, Clock clock) {
    this.scheduler = scheduler;
    this.clock = clock;
  }

  /**
   * Schedules the record of a yes.
   *
   * @param event the order it came with
   */
  @EventListener
  void onOffersAgreed(OffersAgreed event) {
    scheduler.scheduleIfNotExists(
        OfferConsentTask.TASK
            .instance(event.orderId().toString())
            .data(
                new OfferConsentTask(
                    event.orderId(),
                    TenantTaskData.currentTenantId(),
                    RequestIdTaskData.currentRequestId()))
            .scheduledTo(clock.instant()));
  }
}
