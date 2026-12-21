package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.payment.domain.IntegrationEvent;
import dev.manish.dishpatch.payment.infrastructure.IntegrationEventRepository;
import java.time.Clock;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Processes one stored Stripe event in the worker. An event already finished is left alone, so a
 * task that runs twice changes nothing. Event types with no handler are marked ignored; the payment
 * and refund handlers come with KAN-115.
 */
@Service
public class StripeEventProcessor {

  private static final Logger LOG = LoggerFactory.getLogger(StripeEventProcessor.class);

  private final IntegrationEventRepository events;
  private final Clock clock;

  /**
   * Creates the processor.
   *
   * @param events reads and updates stored events
   * @param clock when an event finished
   */
  public StripeEventProcessor(IntegrationEventRepository events, Clock clock) {
    this.events = events;
    this.clock = clock;
  }

  /**
   * Processes a stored event of the current tenant.
   *
   * @param eventId the stored event
   */
  @Transactional
  public void process(UUID eventId) {
    events
        .findById(eventId)
        .filter(event -> event.getStatus() == IntegrationEvent.Status.RECEIVED)
        .ifPresent(event -> {
          LOG.info("No handler for Stripe event type {}; ignored", event.getEventType());
          event.markIgnored(clock.instant());
        });
  }
}
