package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.Refund;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.repository.Repository;

/** Refunds in the current tenant. */
public interface RefundRepository extends Repository<Refund, UUID> {

  /**
   * Saves a refund with its items.
   *
   * @param refund the refund
   * @return the saved refund
   */
  Refund saveAndFlush(Refund refund);

  /**
   * Finds a refund.
   *
   * @param id the refund
   * @return the refund, or empty when the tenant has no such refund
   */
  Optional<Refund> findById(UUID id);

  /**
   * An order's refunds, oldest first, with their items.
   *
   * @param orderId the order
   * @param limit the most to return
   * @return the refunds
   */
  @EntityGraph(attributePaths = "items")
  List<Refund> findByOrderIdOrderByCreatedAtAscIdAsc(UUID orderId, Limit limit);

  /**
   * The refund with a provider id.
   *
   * @param externalId the provider's id, such as {@code re_123}
   * @return the refund, or empty when the tenant has none with that id
   */
  Optional<Refund> findByExternalId(String externalId);
}
