package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents.EnteredCard;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents.Intent;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Starts card payments for orders (KAN-111). Each order has at most one live Stripe PaymentIntent
 * for its stored total; asking again returns the same one. Every create carries an idempotency key
 * made from the order and the attempt number, so a retry, or two requests at once, still make only
 * one intent. A new attempt starts only once the previous intent was cancelled.
 *
 * <p>Stripe is called outside any database transaction, so a slow answer never holds a connection
 * or a lock.
 */
@Service
public class PaymentIntents {

  /** Longer than Stripe may take to price and charge a card, its retries included. */
  private static final Duration CONFIRMING = Duration.ofMinutes(2);

  private final PayableOrders orders;
  private final PaymentRepository payments;
  private final StripePaymentIntents stripe;
  private final SavedCards savedCards;
  private final PaymentSettlement settlement;
  private final Clock clock;
  private final TransactionTemplate transactions;

  /**
   * Creates the service.
   *
   * @param orders reads orders
   * @param payments reads and saves payment attempts
   * @param stripe calls Stripe
   * @param savedCards knows the customers whose cards are saved
   * @param settlement applies what Stripe answers, as it does for a webhook
   * @param clock tells how long a card keeps a payment to itself
   * @param transactionManager writes each payment in its own short transaction
   */
  PaymentIntents(
      PayableOrders orders,
      PaymentRepository payments,
      StripePaymentIntents stripe,
      SavedCards savedCards,
      PaymentSettlement settlement,
      Clock clock,
      PlatformTransactionManager transactionManager) {
    this.orders = orders;
    this.payments = payments;
    this.stripe = stripe;
    this.savedCards = savedCards;
    this.settlement = settlement;
    this.clock = clock;
    this.transactions = new TransactionTemplate(transactionManager);
  }

  /**
   * Starts paying for an order, or picks up the payment already started.
   *
   * @param orderId the order
   * @param payer the customer, or a manager or owner taking the payment for them
   * @return what the checkout page needs
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND} when the order does not
   *     exist or is not the caller's to pay, {@link PaymentErrorCode#PAYMENT_NOT_NEEDED}, {@link
   *     PaymentErrorCode#ORDER_ALREADY_PAID}, {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED} or
   *     {@link PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public PaymentStart start(UUID orderId, Payer payer) {
    PayableOrder order =
        orders.find(orderId).filter(payer::mayPayFor).orElseThrow(PaymentIntents::notFound);
    requirePayable(order);
    Optional<Payment> latest = payments.findFirstByOrderIdOrderByAttemptDesc(orderId);
    if (latest.isPresent() && latest.get().isLive()) {
      Payment payment = latest.get();
      Optional<Intent> intent = stripe.retrieve(order.locationId(), payment.getExternalId());
      // An intent the location's account no longer has can never be paid, so it ends like a
      // cancelled one and the next attempt starts.
      Payment current =
          intent
              .map(found -> settled(payment.getId(), found))
              .orElseGet(() -> refreshed(payment.getId(), PaymentStatus.CANCELED));
      if (current.isLive() && intent.isPresent()) {
        if (!isLeftOnAnotherAccount(current)) {
          return started(current, intent.get());
        }
        // The next attempt is collected by the account that the location has now.
        Intent ended = stripe.cancel(order.locationId(), current.getExternalId());
        settled(current.getId(), ended);
        if (ended.status() != PaymentStatus.CANCELED) {
          return started(current, ended);
        }
      }
    }
    int attempt = latest.map(payment -> payment.getAttempt() + 1).orElse(1);
    Intent intent =
        stripe.create(
            new StripePaymentIntents.NewIntent(
                TenantContext.require(),
                order.id(),
                order.locationId(),
                order.orderNumber(),
                order.total(),
                order.dishpatchFee(),
                orders.offersCreditCardSurcharge(orderId)),
            idempotencyKey(orderId, attempt));
    Payment payment = record(order, attempt, intent);
    endIfCancelledMeanwhile(payment);
    return started(payment, intent);
  }

  /**
   * Pays for an order with the card the customer entered, confirmed on the server as Stripe's
   * server-side confirmation does (KAN-238). Stripe reports the card's funding first, so the order
   * adds the credit card surcharge its checkout disclosed only for a credit card, a wallet's credit
   * card included, and never for debit, prepaid or unknown funding. The intent's amount then
   * follows the order's total and the intent is confirmed. When the customer's bank still has to
   * approve, the answer's status says so and the checkout page finishes with the client secret.
   *
   * <p>An order that offers the surcharge is charged by this server alone (KAN-330), so after the
   * bank's approval its payment waits here once more: the checkout page asks again with the same
   * token, and the card already priced is charged. A new token is another card, which is priced and
   * confirmed like the first.
   *
   * @param orderId the order
   * @param payer the customer, or a manager or owner taking the payment for them
   * @param confirmationToken what the customer entered, made by Stripe.js
   * @return the payment after the confirmation
   * @throws DomainException with the codes of {@link #start}, {@link
   *     PaymentErrorCode#PAYMENT_IN_PROGRESS} when the payment is already being confirmed, or
   *     {@link PaymentErrorCode#PAYMENT_CARD_REFUSED} when Stripe declines the card or its details
   */
  public PaymentStart confirm(UUID orderId, Payer payer, String confirmationToken) {
    PaymentStart started = start(orderId, payer);
    Payment payment = payments.findById(started.paymentId()).orElseThrow(PaymentIntents::notFound);
    if (payment.getStatus() != PaymentStatus.REQUIRES_PAYMENT_METHOD
        && payment.getStatus() != PaymentStatus.REQUIRES_CONFIRMATION) {
      throw new DomainException(
          PaymentErrorCode.PAYMENT_IN_PROGRESS,
          "This payment is already being confirmed or waits for the customer's bank.");
    }
    claim(payment.getId());
    try {
      return priceAndCharge(orderId, payer, confirmationToken, payment);
    } finally {
      inTransaction(() -> {
        payments.doneConfirming(payment.getId());
        return true;
      });
    }
  }

  /**
   * Keeps the payment for this card until Stripe answered. A card entered in another tab at the
   * same moment would change the order's total while this one is charged.
   */
  private void claim(UUID paymentId) {
    boolean free;
    try {
      free =
          Boolean.TRUE.equals(
              inTransaction(() -> {
                Payment current =
                    payments.findById(paymentId).orElseThrow(PaymentIntents::notFound);
                Instant now = clock.instant();
                boolean claimed = current.confirming(now, now.plus(CONFIRMING));
                if (claimed) {
                  payments.saveAndFlush(current);
                }
                return claimed;
              }));
    } catch (OptimisticLockingFailureException takenMeanwhile) {
      free = false;
    }
    if (!free) {
      throw new DomainException(
          PaymentErrorCode.PAYMENT_IN_PROGRESS, "Another card is being charged for this order.");
    }
  }

  private PaymentStart priceAndCharge(
      UUID orderId, Payer payer, String confirmationToken, Payment payment) {
    UUID locationId = payment.getLocationId();
    if (payment.getStatus() == PaymentStatus.REQUIRES_CONFIRMATION
        && orders.offersCreditCardSurcharge(orderId)
        && stripe.confirmedWith(locationId, payment.getExternalId(), confirmationToken)) {
      Intent finished =
          stripe.confirmApproved(
              locationId,
              payment.getExternalId(),
              "%s-approved-%s"
                  .formatted(idempotencyKey(orderId, payment.getAttempt()), confirmationToken));
      return started(settled(payment.getId(), finished), finished);
    }
    EnteredCard card = stripe.card(locationId, confirmationToken);
    // Only the customer themselves pays with their saved cards or saves one, never staff for them.
    Optional<String> customerId =
        card.kept() && payer instanceof Payer.Customer(UUID userId)
            ? savedCards.customerId(userId, locationId)
            : Optional.empty();
    Money total = orders.chargeCreditCardSurcharge(orderId, card.funding());
    inTransaction(() -> {
      Payment current = payments.findById(payment.getId()).orElseThrow(PaymentIntents::notFound);
      current.reprice(total);
      return payments.saveAndFlush(current);
    });
    Intent intent =
        stripe.confirm(
            locationId,
            payment.getExternalId(),
            total,
            confirmationToken,
            customerId,
            "%s-confirm-%s"
                .formatted(idempotencyKey(orderId, payment.getAttempt()), confirmationToken));
    return started(settled(payment.getId(), intent), intent);
  }

  /**
   * Checks the order again once its new intent is saved (KAN-253). An order cancelled while Stripe
   * created the intent has its intent cancelled here, so the customer is not handed a secret they
   * could still pay with. The follow-up of the cancellation reads the saved intent too, so if this
   * check runs before the cancellation commits, that follow-up cancels it.
   */
  private void endIfCancelledMeanwhile(Payment payment) {
    if (orders.find(payment.getOrderId()).filter(PayableOrder::isCancelled).isEmpty()) {
      return;
    }
    Intent cancelled = stripe.cancel(payment.getLocationId(), payment.getExternalId());
    settled(payment.getId(), cancelled);
    throw new DomainException(
        PaymentErrorCode.PAYMENT_NOT_NEEDED,
        "This order was cancelled, so it takes no card payment.");
  }

  /** Whether a payment nobody confirmed yet waits on an account that its location no longer has. */
  private boolean isLeftOnAnotherAccount(Payment payment) {
    return (payment.getStatus() == PaymentStatus.REQUIRES_PAYMENT_METHOD
            || payment.getStatus() == PaymentStatus.REQUIRES_CONFIRMATION
            || payment.getStatus() == PaymentStatus.REQUIRES_ACTION)
        && payment
            .getProviderAccountId()
            .filter(account -> !account.equals(stripe.accountId(payment.getLocationId())))
            .isPresent();
  }

  /**
   * The idempotency key of one attempt. Stripe keeps keys for at least 24 hours, so the same
   * attempt asked for again within that time gets the same intent.
   *
   * @param orderId the order
   * @param attempt the attempt number
   * @return the key
   */
  static String idempotencyKey(UUID orderId, int attempt) {
    return "order-%s-payment-%d".formatted(orderId, attempt);
  }

  private static void requirePayable(PayableOrder order) {
    if (!order.payableOnline() || order.isCancelled()) {
      throw new DomainException(
          PaymentErrorCode.PAYMENT_NOT_NEEDED,
          "This order is paid in cash or was cancelled, so it takes no card payment.");
    }
    if (order.total().amount().signum() <= 0) {
      throw new DomainException(
          PaymentErrorCode.PAYMENT_NOT_NEEDED,
          "This order's total is zero, so there is nothing to pay.");
    }
    if (!order.awaitingPayment()) {
      throw new DomainException(
          PaymentErrorCode.ORDER_ALREADY_PAID, "This order's payment has already arrived.");
    }
  }

  /**
   * Applies what Stripe answered through the settlement its webhooks use, so a payment Stripe says
   * succeeded pays its order at once, even if the webhook never arrives (KAN-334). When another
   * request changed the payment meanwhile, which may have been for something else such as its
   * processing fee, the answer is applied once more to the row it left.
   */
  private Payment settled(UUID paymentId, Intent intent) {
    try {
      settlement.settle(intent.payment());
    } catch (OptimisticLockingFailureException changedMeanwhile) {
      try {
        settlement.settle(intent.payment());
      } catch (OptimisticLockingFailureException changedAgain) {
        // Stripe's webhooks are settling it at this moment; their row is the answer.
      }
    }
    return payments.findById(paymentId).orElseThrow(PaymentIntents::notFound);
  }

  /**
   * Saves the status Stripe reported. When another request saved the same attempt first, its row
   * holds the status Stripe reported to it, so that row is the answer.
   */
  private Payment refreshed(UUID paymentId, PaymentStatus status) {
    try {
      return inTransaction(() -> refresh(paymentId, status));
    } catch (OptimisticLockingFailureException savedMeanwhile) {
      return payments.findById(paymentId).orElseThrow(PaymentIntents::notFound);
    }
  }

  private Payment refresh(UUID paymentId, PaymentStatus status) {
    Payment payment = payments.findById(paymentId).orElseThrow(PaymentIntents::notFound);
    payment.update(status);
    return payments.saveAndFlush(payment);
  }

  /**
   * Saves the new attempt. When another request for the same attempt saved it first, the same
   * idempotency key gave both the same intent, so the saved row is the answer.
   */
  private Payment record(PayableOrder order, int attempt, Intent intent) {
    String accountId = stripe.accountId(order.locationId());
    try {
      return inTransaction(() ->
          payments.saveAndFlush(
              Payment.stripe(
                      order.id(),
                      order.locationId(),
                      attempt,
                      intent.id(),
                      intent.status(),
                      order.total(),
                      order.dishpatchFee(),
                      order.estimatedProcessingFee())
                  .collectedBy(accountId)));
    } catch (DataIntegrityViolationException alreadySaved) {
      return payments
          .findFirstByOrderIdOrderByAttemptDesc(order.id())
          .filter(payment -> payment.getExternalId().equals(intent.id()))
          .orElseThrow(() -> alreadySaved);
    }
  }

  private PaymentStart started(Payment payment, Intent intent) {
    return new PaymentStart(
        payment.getId(),
        intent.clientSecret(),
        stripe.publishableKey(payment.getLocationId()),
        payment.getProviderAccountId().orElseGet(() -> stripe.accountId(payment.getLocationId())),
        payment.getStatus(),
        payment.getAmount());
  }

  private <T> T inTransaction(Supplier<T> work) {
    return transactions.execute(status -> work.get());
  }

  private static DomainException notFound() {
    return new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order.");
  }
}
