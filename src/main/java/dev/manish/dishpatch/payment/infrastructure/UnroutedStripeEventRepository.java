package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.UnroutedStripeEvent;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Stripe events that name no connected account Dishpatch knows (KAN-217). */
public interface UnroutedStripeEventRepository extends Repository<UnroutedStripeEvent, UUID> {

  /**
   * Keeps an event and writes it now, so a redelivery fails on the event id here.
   *
   * @param event the event
   * @return the saved event
   */
  UnroutedStripeEvent saveAndFlush(UnroutedStripeEvent event);
}
