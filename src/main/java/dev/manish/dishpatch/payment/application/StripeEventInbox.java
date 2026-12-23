package dev.manish.dishpatch.payment.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.payment.domain.IntegrationEvent;
import dev.manish.dishpatch.payment.infrastructure.IntegrationEventRepository;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stores a verified Stripe event and schedules its processing in one transaction (ADR 0013), so an
 * event is never lost and never processed without being stored.
 */
@Service
public class StripeEventInbox {

  private final IntegrationEventRepository events;
  private final StripePayloadRedactor redactor;
  private final SchedulerClient scheduler;
  private final Clock clock;

  /**
   * Creates the inbox.
   *
   * @param events stores events
   * @param redactor drops billing and card details before storage (KAN-260)
   * @param scheduler schedules their processing
   * @param clock when the task runs
   */
  public StripeEventInbox(
      IntegrationEventRepository events,
      StripePayloadRedactor redactor,
      SchedulerClient scheduler,
      Clock clock) {
    this.events = events;
    this.redactor = redactor;
    this.scheduler = scheduler;
    this.clock = clock;
  }

  /**
   * Stores an event and schedules its processing.
   *
   * @param locationId the location whose account sent it
   * @param eventId Stripe's id for the event
   * @param type Stripe's event type
   * @param payload the event as Stripe sent it; only handler fields are stored (KAN-260)
   * @throws org.springframework.dao.DataIntegrityViolationException when the event id is already
   *     stored, so the delivery is a duplicate
   */
  @Transactional
  public void store(UUID locationId, String eventId, String type, Map<String, Object> payload) {
    IntegrationEvent event =
        events.saveAndFlush(
            IntegrationEvent.received(
                locationId, IntegrationProvider.STRIPE, eventId, type, redactor.redact(payload)));
    scheduler.scheduleIfNotExists(
        StripeEventTask.TASK
            .instance(event.getId().toString())
            .data(StripeEventTask.of(event.getId()))
            .scheduledTo(clock.instant()));
  }
}
