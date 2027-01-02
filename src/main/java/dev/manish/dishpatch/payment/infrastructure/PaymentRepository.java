package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentProvider;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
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
   * What a payment at a till was made with and where, read before its order and its drawer are
   * locked. None of it ever changes, so it may be read then.
   *
   * @param id the payment
   * @param orderId its order
   * @return where it was made, or empty when the order has no such payment at a till
   */
  @Query(
      """
      select p.provider as provider, p.deviceId as deviceId, p.createdAt as createdAt
      from Payment p
      where p.id = :id and p.orderId = :orderId and p.deviceId is not null
      """)
  Optional<TakenAt> findTakenAt(UUID id, UUID orderId);

  /**
   * An order's newest succeeded payment that counts, without a lock, for a refund preview.
   *
   * @param orderId the order
   * @param status {@link PaymentStatus#SUCCEEDED}
   * @return the payment, or empty when the order has no payment in that status
   */
  @Query(
      """
      select p from Payment p
      where p.orderId = :orderId and p.status = :status and p.counted = true
      order by p.attempt desc limit 1
      """)
  Optional<Payment> readFirstByOrderIdAndStatusOrderByAttemptDesc(
      UUID orderId, PaymentStatus status);

  /**
   * An order's succeeded payment that counts, locked until the transaction ends, so two refunds of
   * one order are checked one after the other against what is left.
   *
   * @param orderId the order
   * @param status {@link PaymentStatus#SUCCEEDED}
   * @return the payment, or empty when the order has no payment in that status
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      """
      select p from Payment p
      where p.orderId = :orderId and p.status = :status and p.counted = true
      order by p.attempt desc limit 1
      """)
  Optional<Payment> findFirstByOrderIdAndStatusOrderByAttemptDesc(
      UUID orderId, PaymentStatus status);

  /**
   * The Stripe account that collects a payment.
   *
   * @param externalId the PaymentIntent id
   * @return Stripe's id for the account, or empty when the tenant has no such payment
   */
  @Query("select p.providerAccountId from Payment p where p.externalId = :externalId")
  Optional<String> findAccountByExternalId(String externalId);

  /**
   * The payments of an account that did not end yet.
   *
   * @param accountId Stripe's id for the account
   * @param ended the statuses that end a payment
   * @param limit the most to return
   * @return the payments, the newest first
   */
  List<Payment> findByProviderAccountIdAndStatusNotInOrderByCreatedAtDescIdDesc(
      String accountId, Collection<PaymentStatus> ended, Limit limit);

  /**
   * Frees a payment for the next card once the last one was answered.
   *
   * @param id the payment
   */
  @Modifying
  @Query("update Payment p set p.confirmingUntil = null where p.id = :id")
  void doneConfirming(UUID id);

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
   * The payment of an order that a reader asks the guest's card for (KAN-374). There is at most
   * one.
   *
   * @param orderId the order
   * @return it, or empty for none
   */
  @Query(
      """
      select p from Payment p
      where p.orderId = :orderId
        and p.provider = dev.manish.dishpatch.payment.domain.PaymentProvider.CARD_READER
        and p.status not in (dev.manish.dishpatch.payment.domain.PaymentStatus.SUCCEEDED,
                             dev.manish.dishpatch.payment.domain.PaymentStatus.CANCELED)
      """)
  Optional<Payment> findOnReader(UUID orderId);

  /**
   * The payment that a till's request started on a reader, when the same request comes again.
   *
   * @param orderId the order
   * @param requestKey the till's key for the request
   * @return it, or empty when the request is new
   */
  Optional<Payment> findByOrderIdAndRequestKey(UUID orderId, String requestKey);

  /**
   * The order of a payment on a reader, without reading the payment: whoever settles it locks the
   * order first.
   *
   * @param externalId the PaymentIntent id
   * @return the order, or empty for any other payment
   */
  @Query(
      """
      select p.orderId from Payment p
      where p.externalId = :externalId
        and p.provider = dev.manish.dishpatch.payment.domain.PaymentProvider.CARD_READER
      """)
  Optional<UUID> findOrderOnReader(String externalId);

  /**
   * Whether a reader asks a guest for their card.
   *
   * @param readerId the reader
   * @return true while it does, and until staff end a payment that it failed
   */
  @Query(
      """
      select count(p) > 0 from Payment p
      where p.cardReaderId = :readerId
        and p.status not in (dev.manish.dishpatch.payment.domain.PaymentStatus.SUCCEEDED,
                             dev.manish.dishpatch.payment.domain.PaymentStatus.CANCELED)
      """)
  boolean isAskedFor(String readerId);

  /**
   * The payments that readers were asked for and nobody finished.
   *
   * @param before only those that started before this
   * @param limit the most to read
   * @return their ids, oldest first
   */
  @Query(
      """
      select p.id from Payment p
      where p.provider = dev.manish.dishpatch.payment.domain.PaymentProvider.CARD_READER
        and p.status not in (dev.manish.dishpatch.payment.domain.PaymentStatus.SUCCEEDED,
                             dev.manish.dishpatch.payment.domain.PaymentStatus.CANCELED)
        and p.createdAt < :before
      order by p.createdAt, p.id
      """)
  List<UUID> findLeftOnReaders(Instant before, Limit limit);

  /**
   * Succeeded card payments, oldest first, whose processing fee Stripe never reported since before
   * a time, and that are not flagged yet (KAN-225).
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
        and p.provider in (dev.manish.dishpatch.payment.domain.PaymentProvider.STRIPE,
                           dev.manish.dishpatch.payment.domain.PaymentProvider.CARD_READER)
        and p.createdAt < :before
      order by p.createdAt, p.id
      """)
  List<Payment> findMissingProcessingFees(PaymentStatus status, Instant before, Limit limit);

  /**
   * The orders behind some charges, for the entries of a payout (KAN-319).
   *
   * @param ids the provider's ids, which may include ids of other things
   * @return the order of each charge the tenant has
   */
  @BoundedResult("a lookup by at most the entries read for one payout")
  @Query(
      """
      select x.chargeId as sourceId, x.orderId as orderId from Payment x where x.chargeId in :ids
      """)
  List<SourceOrder> findOrdersByChargeIdIn(Collection<String> ids);

  /**
   * A location's card sales and what processing them cost since a time (KAN-319). A payment whose
   * real fee Stripe has not reported yet counts with its estimate.
   *
   * @param locationId the location
   * @param currency only payments in this currency
   * @param status {@link PaymentStatus#SUCCEEDED}
   * @param from payments started at or after this
   * @return the sums, zero when there are none
   */
  @Query(
      """
      select coalesce(sum(p.amount), 0) as sales,
             coalesce(sum(coalesce(p.actualProcessingFee, p.estimatedProcessingFee)), 0) as fees
      from Payment p
      where p.locationId = :locationId and p.currency = :currency and p.status = :status
        and p.counted = true and p.createdAt >= :from
        and p.provider in (dev.manish.dishpatch.payment.domain.PaymentProvider.STRIPE,
                           dev.manish.dishpatch.payment.domain.PaymentProvider.CARD_READER)
      """)
  CardSales sumCardSales(UUID locationId, String currency, PaymentStatus status, Instant from);

  /**
   * Where a payment was taken.
   *
   * @param provider what it was made with
   * @param deviceId the paired till
   * @param createdAt when
   */
  record TakenAt(PaymentProvider provider, UUID deviceId, Instant createdAt) {}

  /**
   * Card sales and their cost.
   *
   * @param sales what customers paid by card
   * @param fees the processor's fees
   */
  record CardSales(BigDecimal sales, BigDecimal fees) {}
}
