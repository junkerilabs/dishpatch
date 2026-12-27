package dev.manish.dishpatch.payment;

import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** What the restaurant is told about a dispute it still has to answer (KAN-234). */
public interface DisputeNotices {

  /**
   * An open dispute in the bound tenant.
   *
   * @param disputeId the dispute
   * @return what to tell, or empty when the tenant has no such dispute or it is closed
   */
  Optional<DisputeNotice> findOpen(UUID disputeId);

  /**
   * An open dispute.
   *
   * @param locationId the order's location
   * @param orderNumber the number staff and the customer see
   * @param amount the disputed amount
   * @param inquiry whether the bank only asks so far, without taking the money
   * @param evidenceDueBy when the restaurant's answer is due, if Stripe says
   */
  record DisputeNotice(
      UUID locationId,
      String orderNumber,
      Money amount,
      boolean inquiry,
      Optional<Instant> evidenceDueBy) {}
}
