package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.loyalty.domain.LoyaltyOrder;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.Repository;

/** Reads and saves the current tenant's loyalty records of orders. */
public interface LoyaltyOrderRepository extends Repository<LoyaltyOrder, UUID> {

  /**
   * Saves a new or changed record and writes it at once, so a second record for one order fails
   * here.
   *
   * @param order the record
   * @return the saved record
   */
  LoyaltyOrder saveAndFlush(LoyaltyOrder order);

  /**
   * Removes a record, of an order that takes its points back before anybody paid it.
   *
   * @param order the record
   */
  void delete(LoyaltyOrder order);

  /** Writes what was saved and removed so far, so another record of the same order can follow. */
  void flush();

  /**
   * Finds an order's record and locks it until the transaction ends, so an earn, a cancel and a
   * refund of one order run one at a time.
   *
   * @param orderId the order
   * @return the record, or empty when loyalty took no part in the order
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<LoyaltyOrder> findLockedByOrderId(UUID orderId);

  /**
   * Finds an order's record, so placing an order twice returns what the first call recorded.
   *
   * @param orderId the order
   * @return the record, or empty when loyalty took no part in the order yet
   */
  Optional<LoyaltyOrder> findByOrderId(UUID orderId);

  /**
   * Whether a member has an order that is not reversed, so a new one is not their first.
   *
   * @param memberId the member
   * @param status {@link LoyaltyOrder.Status#REVERSED}
   * @return true when they have one
   */
  boolean existsByMemberIdAndStatusNot(UUID memberId, LoyaltyOrder.Status status);
}
