package dev.manish.dishpatch.delivery.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.delivery.domain.DeliveryEvent;
import dev.manish.dishpatch.delivery.infrastructure.DeliveryEventRepository;
import java.time.Clock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stores a webhook and schedules the delivery's update in one transaction (ADR 0013), so none is
 * lost once DoorDash was told it arrived.
 */
@Service
public class DeliveryEventInbox {

  private final DeliveryEventRepository events;
  private final SchedulerClient scheduler;
  private final Clock clock;

  /**
   * Creates the inbox.
   *
   * @param events stores events
   * @param scheduler schedules the updates
   * @param clock when they run
   */
  DeliveryEventInbox(DeliveryEventRepository events, SchedulerClient scheduler, Clock clock) {
    this.events = events;
    this.scheduler = scheduler;
    this.clock = clock;
  }

  /**
   * Stores an event and schedules the update.
   *
   * @param event the event
   * @throws org.springframework.dao.DataIntegrityViolationException when the event is already
   *     stored, so the webhook is a repeat
   */
  @Transactional
  public void store(DeliveryEvent event) {
    DeliveryEvent saved = events.saveAndFlush(event);
    scheduler.scheduleIfNotExists(
        DeliveryTask.REFRESH
            .instance(saved.getId().toString())
            .data(DeliveryTask.of(saved.getDeliveryId()))
            .scheduledTo(clock.instant()));
  }
}
