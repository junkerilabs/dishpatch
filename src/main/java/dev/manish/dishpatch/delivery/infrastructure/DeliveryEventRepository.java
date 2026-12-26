package dev.manish.dishpatch.delivery.infrastructure;

import dev.manish.dishpatch.delivery.domain.DeliveryEvent;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Saves the webhooks DoorDash sent, for the current tenant. */
public interface DeliveryEventRepository extends Repository<DeliveryEvent, UUID> {

  /**
   * Saves an event and writes it now, so a repeat fails here.
   *
   * @param event the event
   * @return the saved event
   */
  DeliveryEvent saveAndFlush(DeliveryEvent event);
}
