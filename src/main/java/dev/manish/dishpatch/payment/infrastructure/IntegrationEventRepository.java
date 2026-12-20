package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.IntegrationEvent;
import dev.manish.dishpatch.shared.integration.IntegrationProvider;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.repository.Repository;

/** Reads and saves integration events for the current tenant. */
public interface IntegrationEventRepository extends Repository<IntegrationEvent, UUID> {

  /**
   * Saves an event and writes it now, so a redelivered webhook fails here with Spring's {@code
   * DataIntegrityViolationException} rather than at commit.
   *
   * @param event the event
   * @return the saved event
   */
  IntegrationEvent saveAndFlush(IntegrationEvent event);

  /**
   * Finds an event.
   *
   * @param id the event id
   * @return the event, or empty when this tenant has none with that id
   */
  Optional<IntegrationEvent> findById(UUID id);

  /**
   * Finds a received webhook by the provider's id.
   *
   * @param provider the provider
   * @param externalEventId the provider's event id
   * @return the event, or empty when this tenant has not received it
   */
  Optional<IntegrationEvent> findByProviderAndExternalEventId(
      IntegrationProvider provider, String externalEventId);

  /**
   * The oldest events in a status, for the worker.
   *
   * @param status the status, usually {@link IntegrationEvent.Status#RECEIVED}
   * @param limit how many at most
   * @return the events, oldest first
   */
  List<IntegrationEvent> findByStatusOrderByCreatedAt(IntegrationEvent.Status status, Limit limit);
}
