package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Query;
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

  /**
   * What one staff member has asked to give back in a window, for the cumulative manager limit
   * (KAN-254). Aggregated in the database, never by loading refunds.
   *
   * @param requestedBy who asked
   * @param currency only refunds in this currency, since amounts in two currencies don't add up
   * @param statuses the statuses that count, pending and succeeded
   * @param from the window's start, included
   * @param to the window's end, excluded
   * @return the total, zero when there are none
   */
  @Query(
      """
      select coalesce(sum(r.amount), 0) from Refund r
      where r.requestedBy = :requestedBy and r.currency = :currency and r.status in :statuses
        and r.createdAt >= :from and r.createdAt < :to
      """)
  BigDecimal sumRequestedBetween(
      UUID requestedBy,
      String currency,
      Collection<RefundStatus> statuses,
      Instant from,
      Instant to);

  /**
   * What one staff member has asked to give back on one order, for the cumulative manager limit
   * (KAN-254).
   *
   * @param orderId the order
   * @param requestedBy who asked
   * @param statuses the statuses that count, pending and succeeded
   * @return the total, zero when there are none
   */
  @Query(
      """
      select coalesce(sum(r.amount), 0) from Refund r
      where r.orderId = :orderId and r.requestedBy = :requestedBy and r.status in :statuses
      """)
  BigDecimal sumRequestedForOrder(
      UUID orderId, UUID requestedBy, Collection<RefundStatus> statuses);

  /**
   * What has been asked to give back on one order by anyone, for marking an owner's refund as an
   * override of the managers' limit (KAN-254).
   *
   * @param orderId the order
   * @param statuses the statuses that count, pending and succeeded
   * @return the total, zero when there are none
   */
  @Query(
      """
      select coalesce(sum(r.amount), 0) from Refund r
      where r.orderId = :orderId and r.status in :statuses
      """)
  BigDecimal sumForOrder(UUID orderId, Collection<RefundStatus> statuses);
}
