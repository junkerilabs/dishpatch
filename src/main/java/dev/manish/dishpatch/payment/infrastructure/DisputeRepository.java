package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.Dispute;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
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
   * One dispute.
   *
   * @param id the dispute
   * @return the dispute, or empty when the tenant has none with that id
   */
  Optional<Dispute> findById(UUID id);

  /**
   * One page of a location's disputes.
   *
   * @param locationId the location
   * @param pageable the page and order
   * @return the disputes
   */
  Page<Dispute> findByLocationId(UUID locationId, Pageable pageable);

  /**
   * An order's disputes, oldest first.
   *
   * @param orderId the order
   * @param limit the most to return
   * @return the disputes
   */
  List<Dispute> findByOrderIdOrderByCreatedAtAscIdAsc(UUID orderId, Limit limit);

  /**
   * The orders behind some disputes, for the entries of a payout (KAN-319).
   *
   * @param ids the provider's ids, which may include ids of other things
   * @return the order of each dispute the tenant has
   */
  @BoundedResult("a lookup by at most the entries read for one payout")
  @Query(
      """
      select x.externalId as sourceId, x.orderId as orderId from Dispute x where x.externalId in :ids
      """)
  List<SourceOrder> findOrdersByExternalIdIn(Collection<String> ids);
}
