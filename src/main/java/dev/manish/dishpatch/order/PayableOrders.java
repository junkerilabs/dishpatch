package dev.manish.dishpatch.order;

import dev.manish.dishpatch.pricing.CardFunding;
import dev.manish.dishpatch.pricing.RefundableOrder;
import dev.manish.dishpatch.shared.Money;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Reads orders for the payment module and records their payments (KAN-111, KAN-112). */
public interface PayableOrders {

  /**
   * An order in the current tenant.
   *
   * @param orderId the order
   * @return the order, or empty when the tenant has no such order
   */
  Optional<PayableOrder> find(UUID orderId);

  /**
   * Records that an order's verified payment arrived, so staff can accept it (BR-023). A repeat
   * changes nothing. Runs in the caller's transaction.
   *
   * @param orderId the order
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@link
   *     OrderErrorCode#ORDER_NOT_FOUND}
   */
  void markPaid(UUID orderId);

  /**
   * Whether an order still waits to be paid at the restaurant, so a till may take its payment
   * (KAN-375): one that is not paid online, not paid yet, not cancelled, and not free.
   *
   * @param orderId the order
   * @return true when a till may take its payment
   */
  boolean payableAtTill(UUID orderId);

  /**
   * Records that a till took an order's whole total in cash (KAN-375). Runs in the caller's
   * transaction, after {@link #payableAtTill} allowed it.
   *
   * @param orderId the order
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@link
   *     OrderErrorCode#ORDER_NOT_FOUND}
   */
  void markPaidInCash(UUID orderId);

  /**
   * Records that an order's whole total was paid without cash: on the restaurant's own card machine
   * or to a delivery service (KAN-460). As {@link #markPaidInCash} does for cash.
   *
   * @param orderId the order
   * @param type what it was paid with, the card machine or a delivery service
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@link
   *     OrderErrorCode#ORDER_NOT_FOUND}
   */
  void markPaidWithoutCash(UUID orderId, OrderTender.Type type);

  /**
   * Records that an order's whole total was paid with one of the location's own ways to pay
   * (KAN-461). As {@link #markPaidInCash} does for cash.
   *
   * @param orderId the order
   * @param tenderId which way to pay
   * @param name what it is called now, which the order keeps
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@link
   *     OrderErrorCode#ORDER_NOT_FOUND}
   */
  void markPaidWithCustomTender(UUID orderId, UUID tenderId, String name);

  /**
   * An order as a till sees it, locked until the caller's transaction ends, so two tills that take
   * or give back money for it take turns. Call it before reading the order in any other way, and
   * after locking the drawer.
   *
   * @param orderId the order
   * @return the order, or empty when the tenant has no such order
   */
  Optional<TillOrder> lockForTill(UUID orderId);

  /**
   * An order as a till sees it, only to show it.
   *
   * @param orderId the order
   * @return the order, or empty when the tenant has no such order
   */
  Optional<TillOrder> findForTill(UUID orderId);

  /**
   * Records that a till took a part of an order's total, or all that was left of it. Runs in the
   * caller's transaction, after {@link #lockForTill}.
   *
   * @param orderId the order
   * @param amount what was paid, with the tip
   * @param tip the tip in it, which the order's total grows by
   * @param ways how the order is paid now, each way once
   * @return the order after it
   */
  TillOrder recordTillPayment(UUID orderId, Money amount, Money tip, Collection<TillWay> ways);

  /**
   * Records a card that a reader at a till charged already (KAN-374), or money that was to go back
   * to it and did not. Unlike {@link #recordTillPayment} it takes more than is left, which the
   * order then has to give back.
   *
   * @param orderId the order, which {@link TillOrder#adjustable} allows
   * @param amount what was charged, with the tip
   * @param tip the tip in it, which the order's total grows by
   * @param ways how the order is paid now, each way once
   * @return the order after it
   */
  TillOrder recordTillCharge(UUID orderId, Money amount, Money tip, Collection<TillWay> ways);

  /**
   * Records that a till gave back a part of what was paid, because the order comes to less now or
   * because the guest pays that part another way. It is no refund: the total says so already.
   *
   * @param orderId the order
   * @param amount what went back, with the tip
   * @param tip the tip in it, which the order's total shrinks by
   * @param ways how the order is paid now, each way once; empty when nothing is paid any more
   * @return the order after it
   */
  TillOrder recordTillReturn(UUID orderId, Money amount, Money tip, Collection<TillWay> ways);

  /**
   * Records that an order's payments at tills were put right: another tip, or another way to pay.
   *
   * @param orderId the order
   * @param moreTip how much more the tip is; negative for less
   * @param ways how the order is paid now, each way once
   * @return the order after it
   */
  TillOrder recordTillCorrection(UUID orderId, Money moreTip, Collection<TillWay> ways);

  /**
   * Who cancelled an order, so the refund its cancellation sets off can be recorded as theirs
   * (KAN-253).
   *
   * @param orderId the order
   * @return who cancelled it, or empty when it is not cancelled or the system cancelled it
   */
  Optional<OrderCanceller> cancelledBy(UUID orderId);

  /**
   * An order's stored amounts and lines, for working out a refund (KAN-117). Refunds still waiting
   * on the provider are not counted here; the payment module adds them.
   *
   * @param orderId the order
   * @return the order, or empty when the tenant has no such order
   */
  Optional<RefundableOrder> refundable(UUID orderId);

  /**
   * Records money given back for an order, by the payment provider (KAN-118) or in cash: the
   * amount, the units an item refund covered, and the order's payment status after it. Runs in the
   * caller's transaction; call it once per settled refund.
   *
   * @param orderId the order
   * @param amount what went back
   * @param units the units per order line for an item refund; empty otherwise
   * @return whether the customer now has everything back, as the order itself decides from its
   *     settled total
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@link
   *     OrderErrorCode#ORDER_NOT_FOUND}
   */
  boolean recordRefund(UUID orderId, Money amount, Map<UUID, Integer> units);

  /**
   * Counts money that a guest's bank took back after a lost dispute as refunded on the order, so
   * that every report shows it. Runs in the caller's transaction; call it once per dispute.
   *
   * @param orderId the order
   * @param amount what the bank took back; no more than the order has left is counted
   * @return the order's refund figures after it, or empty when it has no such order
   */
  Optional<RefundableOrder> recordLostDispute(UUID orderId, Money amount);

  /**
   * Online orders of the current tenant still waiting for their payment, placed before a time and
   * due for a check (not deferred by the sweep, KAN-258), oldest first, for the abandoned order job
   * (KAN-108).
   *
   * @param placedBefore only orders placed before this
   * @param holdingPlacedBefore for orders that hold a catering place or a coupon use, only those
   *     placed before this
   * @param now only orders due for a check at this time
   * @param limit the most to return
   * @return the orders
   */
  List<PayableOrder> awaitingPaymentSince(
      Instant placedBefore, Instant holdingPlacedBefore, Instant now, int limit);

  /**
   * Defers the next abandoned-order check of an order the sweep left or skipped (KAN-258), so stuck
   * orders do not fill every batch. Runs in the caller's transaction.
   *
   * @param orderId the order
   * @param now the current time
   * @param baseDelay the first wait
   * @param maxDelay the longest wait
   * @param backoff whether the sweep left the order (counts and backs off) or only skipped it
   *     because its location's provider did not answer (waits one base delay)
   * @return how many times the sweep has now left this order
   */
  int deferAbandonedCheck(
      UUID orderId, Instant now, Duration baseDelay, Duration maxDelay, boolean backoff);

  /**
   * Cancels an online order whose payment never arrived, through the order state machine, with the
   * system as the actor. Runs in the caller's transaction.
   *
   * @param orderId the order
   * @param reason why, kept in the order's history
   * @return true if the order was cancelled; false if it is no longer waiting for its payment
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@link
   *     OrderErrorCode#ORDER_NOT_FOUND}
   */
  boolean cancelUnpaid(UUID orderId, String reason);

  /**
   * Starts preparing an online order whose payment the abandoned-order check found and recorded
   * (KAN-108). The order goes straight from pending to preparing with the system as the actor, so a
   * paid customer is not left waiting for staff to accept it. An order for a later time that the
   * kitchen does not start yet is accepted instead, and waits for its time (KAN-301). Runs in the
   * caller's transaction, the one that recorded the payment.
   *
   * @param orderId the order
   * @param reason why, kept in the order's history
   * @return true if the order moved; false if it is no longer pending or is not paid, so a repeat
   *     moves nothing
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@link
   *     OrderErrorCode#ORDER_NOT_FOUND}
   */
  boolean startPreparingPaid(UUID orderId, String reason);

  /**
   * Charges the credit card surcharge the order's checkout disclosed for the card about to pay
   * (KAN-238), in a transaction of its own: a credit card adds the disclosed rate, any other card
   * none, and a card tried after a failed one replaces its surcharge. An order that offers no
   * surcharge keeps its total.
   *
   * @param orderId the order
   * @param funding how the paying card is funded, as Stripe reports it
   * @return the total to collect
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@link
   *     OrderErrorCode#ORDER_NOT_FOUND}
   * @throws IllegalStateException if the order's payment already arrived
   */
  Money chargeCreditCardSurcharge(UUID orderId, CardFunding funding);

  /**
   * Whether a credit card pays a surcharge on this order, as its checkout disclosed (KAN-238). The
   * server must then see the card before every charge.
   *
   * @param orderId the order
   * @return true when the order offers a surcharge
   */
  boolean offersCreditCardSurcharge(UUID orderId);
}
