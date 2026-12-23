package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Payments in the current tenant. */
public interface PaymentRepository extends Repository<Payment, UUID> {

  /**
   * Saves a payment and writes it at once, so a duplicate attempt fails here.
   *
   * @param payment the payment
   * @return the saved payment
   */
  Payment saveAndFlush(Payment payment);

  /**
   * Finds a payment.
   *
   * @param id the payment
   * @return the payment, or empty when the tenant has no such payment
   */
  Optional<Payment> findById(UUID id);

  /**
   * Finds a payment by the provider's id for it.
   *
   * @param externalId such as a PaymentIntent id
   * @return the payment, or empty when the tenant has no such payment
   */
  Optional<Payment> findByExternalId(String externalId);

  /**
   * An order's latest attempt.
   *
   * @param orderId the order
   * @return the attempt with the highest number, or empty when the order has none
   */
  Optional<Payment> findFirstByOrderIdOrderByAttemptDesc(UUID orderId);

  /**
   * An order's attempts, oldest first, so a cancelled order's live ones can all be cancelled.
   *
   * @param orderId the order
   * @param limit the most to return
   * @return the attempts
   */
  List<Payment> findByOrderIdOrderByAttemptAsc(UUID orderId, Limit limit);

  /**
   * An order's newest succeeded payment, without a lock, for a refund preview.
   *
   * @param orderId the order
   * @param status {@link PaymentStatus#SUCCEEDED}
   * @return the payment, or empty when the order has no payment in that status
   */
  Optional<Payment> readFirstByOrderIdAndStatusOrderByAttemptDesc(
      UUID orderId, PaymentStatus status);

  /**
   * An order's succeeded payment, locked until the transaction ends, so two refunds of one order
   * are checked one after the other against what is left.
   *
   * @param orderId the order
   * @param status {@link PaymentStatus#SUCCEEDED}
   * @return the payment, or empty when the order has no payment in that status
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<Payment> findFirstByOrderIdAndStatusOrderByAttemptDesc(
      UUID orderId, PaymentStatus status);

  /**
   * Payments with an open flag, for the staff queue (KAN-257).
   *
   * @param pageable the page and sort
   * @return one page, oldest flag first unless sorted otherwise
   */
  Page<Payment> findByFlagReasonIsNotNullAndFlagResolvedAtIsNull(Pageable pageable);

  /**
   * Payments with an open flag at the given locations, for a manager's queue (KAN-257).
   *
   * @param locationIds the locations the manager runs
   * @param pageable the page and sort
   * @return one page
   */
  Page<Payment> findByFlagReasonIsNotNullAndFlagResolvedAtIsNullAndLocationIdIn(
      Collection<UUID> locationIds, Pageable pageable);

  /**
   * The payment of a charge (KAN-225).
   *
   * @param chargeId Stripe's id for the charge, such as {@code ch_123}
   * @return the payment, or empty when the tenant has none for that charge
   */
  Optional<Payment> findByChargeId(String chargeId);

  /**
   * Succeeded payments, oldest first, whose processing fee Stripe never reported since before a
   * time, and that are not flagged yet (KAN-225).
   *
   * @param status {@link PaymentStatus#SUCCEEDED}
   * @param before created before this time
   * @param limit the most to return
   * @return the payments
   */
  @Query(
      """
      select p from Payment p
      where p.status = :status and p.balanceTransactionId is null and p.flaggedAt is null
        and p.createdAt < :before
      order by p.createdAt, p.id
      """)
  List<Payment> findMissingProcessingFees(PaymentStatus status, Instant before, Limit limit);
}
