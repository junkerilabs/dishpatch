package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.Dispute;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.repository.Repository;

/** Disputes in the current tenant (KAN-223). */
public interface DisputeRepository extends Repository<Dispute, UUID> {

  /**
   * Saves a dispute.
   *
   * @param dispute the dispute
   * @return the saved dispute
   */
  Dispute saveAndFlush(Dispute dispute);

  /**
   * The dispute with a provider id.
   *
   * @param externalId the provider's id, such as {@code dp_123}
   * @return the dispute, or empty when the tenant has none with that id
   */
  Optional<Dispute> findByExternalId(String externalId);

  /**
   * An order's disputes, oldest first.
   *
   * @param orderId the order
   * @param limit the most to return
   * @return the disputes
   */
  List<Dispute> findByOrderIdOrderByCreatedAtAscIdAsc(UUID orderId, Limit limit);
}
