package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.coupon.CouponUsage;
import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.application.PaymentSettlement.Settlement;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents.Intent;
import dev.manish.dishpatch.shared.error.DomainException;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Closes online orders whose payment never arrived (KAN-108). Webhooks settle almost every payment,
 * so this only handles the few they missed: a bounded batch of the oldest orders past the limit,
 * one at a time. The provider is asked only when no webhook said how the payment ended. A payment
 * the provider confirms succeeded, and that matches the order, marks it paid and moves it straight
 * to preparing, so a paying customer is not left pending; one still going through is left alone;
 * anything else has its PaymentIntent cancelled first, so no late payment can arrive, and then the
 * order is cancelled through the state machine and its coupon use given back (BR-014). When a
 * location's provider does not answer, the rest of its orders wait for the next run.
 *
 * <p>An order the sweep leaves is deferred with exponential backoff (KAN-258): it carries an
 * attempt count and a next-check time and drops out of the batch until then, so a batch full of
 * stuck orders cannot starve newer ones. Repeatedly left orders are logged at warn. One order
 * failing unexpectedly never stops the batch (KAN-258): it is logged, left and deferred like any
 * other left order, and the rest are still checked.
 */
@Service
@EnableConfigurationProperties(AbandonedOrderProperties.class)
public class AbandonedOrderSweep {

  /** The meter that counts what each run did, tagged by outcome. */
  static final String METER = "dishpatch.abandoned.orders";

  static final String NEVER_PAID = "The online payment never arrived.";

  static final String RECOVERED = "The payment succeeded but its notice never arrived.";

  private static final Logger LOG = LoggerFactory.getLogger(AbandonedOrderSweep.class);

  /** The longest a left order waits before the sweep checks it again (KAN-258). */
  static final Duration MAX_DEFERRAL = Duration.ofHours(24);

  /** Attempts after which a repeatedly left order is logged for staff. */
  static final int WARN_AFTER_ATTEMPTS = 5;

  private final PayableOrders orders;
  private final PaymentRepository payments;
  private final StripePaymentIntents stripe;
  private final PaymentSettlement settlement;
  private final CouponUsage coupons;
  private final AbandonedOrderProperties properties;
  private final Clock clock;
  private final MeterRegistry meters;
  private final TransactionTemplate transactions;

  /**
   * Creates the sweep.
   *
   * @param orders reads and cancels orders
   * @param payments reads the orders' payments
   * @param stripe asks the provider and cancels intents
   * @param settlement applies the provider's answer
   * @param coupons gives coupon uses back
   * @param properties the age limit and batch size
   * @param clock the current time
   * @param meters counts outcomes
   * @param transactionManager cancels each order in its own transaction
   */
  AbandonedOrderSweep(
      PayableOrders orders,
      PaymentRepository payments,
      StripePaymentIntents stripe,
      PaymentSettlement settlement,
      CouponUsage coupons,
      AbandonedOrderProperties properties,
      Clock clock,
      MeterRegistry meters,
      PlatformTransactionManager transactionManager) {
    this.orders = orders;
    this.payments = payments;
    this.stripe = stripe;
    this.settlement = settlement;
    this.coupons = coupons;
    this.properties = properties;
    this.clock = clock;
    this.meters = meters;
    this.transactions = new TransactionTemplate(transactionManager);
  }

  /**
   * Runs one batch for the current tenant.
   *
   * @return how many orders ended each way
   */
  public Map<Outcome, Integer> sweep() {
    return sweep(clock.instant());
  }

  /**
   * Runs one batch for the current tenant as at a given time, so a test can hold the cutoff still
   * while it runs.
   *
   * @param now the time the cutoff is counted back from
   * @return how many orders ended each way
   */
  public Map<Outcome, Integer> sweep(Instant now) {
    List<PayableOrder> due =
        orders.awaitingPaymentSince(
            now.minus(properties.after()),
            now.minus(properties.afterHolding()),
            now,
            properties.batchSize());
    Map<Outcome, Integer> counts = new EnumMap<>(Outcome.class);
    Set<UUID> unreachable = new HashSet<>();
    for (PayableOrder order : due) {
      Outcome outcome;
      if (unreachable.contains(order.locationId())) {
        outcome = Outcome.SKIPPED;
      } else {
        try {
          outcome = close(order);
        } catch (DomainException e) {
          if (e.code() == PaymentErrorCode.PAYMENT_PROVIDER_FAILED
              || e.code() == PaymentErrorCode.PAYMENTS_NOT_CONFIGURED) {
            LOG.warn(
                "Location {}'s payment provider did not answer; its orders wait for the next run",
                order.locationId());
            unreachable.add(order.locationId());
            outcome = Outcome.SKIPPED;
          } else {
            outcome = leftAfterFailure(order, e);
          }
        } catch (RuntimeException e) {
          // Isolated per order (KAN-258): an unexpected failure on one order is logged and the
          // order is left and deferred below, instead of stopping the sweep with the failing
          // order never put back and every later order unchecked.
          outcome = leftAfterFailure(order, e);
        }
      }
      if (outcome == Outcome.LEFT || outcome == Outcome.SKIPPED) {
        defer(order, now, outcome == Outcome.LEFT);
      }
      counts.merge(outcome, 1, Integer::sum);
      meters.counter(METER, "outcome", outcome.tag()).increment();
    }
    meters.counter(METER, "outcome", "checked").increment(due.size());
    return counts;
  }

  /** Logs one order's unexpected failure; the caller leaves and defers it and checks the rest. */
  private Outcome leftAfterFailure(PayableOrder order, RuntimeException failure) {
    LOG.atWarn()
        .setMessage("Abandoned order could not be checked; it is left for the next run")
        .addKeyValue("orderId", order.id())
        .addKeyValue("locationId", order.locationId())
        .setCause(failure)
        .log();
    return Outcome.LEFT;
  }

  /**
   * Defers an order the sweep could not close, in its own transaction: with backoff when it was
   * left, by one interval without counting an attempt when its provider did not answer.
   */
  private void defer(PayableOrder order, Instant now, boolean backoff) {
    Integer attempts;
    try {
      attempts =
          transactions.execute(status ->
              orders.deferAbandonedCheck(
                  order.id(), now, properties.interval(), MAX_DEFERRAL, backoff));
    } catch (RuntimeException e) {
      // Deferring one order failing must not stop the batch either (KAN-258).
      LOG.atWarn()
          .setMessage("Abandoned order could not be deferred; the sweep carries on")
          .addKeyValue("orderId", order.id())
          .setCause(e)
          .log();
      return;
    }
    // A skip keeps the count it had, so only an order the sweep left again warns staff; an outage
    // at the provider must not warn for every skipped order on every run.
    if (backoff && attempts != null && attempts >= WARN_AFTER_ATTEMPTS) {
      LOG.atWarn()
          .setMessage("Abandoned order repeatedly left by the sweep; staff should look")
          .addKeyValue("orderId", order.id())
          .addKeyValue("locationId", order.locationId())
          .addKeyValue("attempts", attempts)
          .log();
    }
  }

  private Outcome close(PayableOrder order) {
    Optional<Payment> latest = payments.findFirstByOrderIdOrderByAttemptDesc(order.id());
    if (latest.isEmpty()) {
      return cancel(order);
    }
    Payment payment = latest.get();
    return switch (payment.getStatus()) {
      // A success that did not mark the order paid was flagged for staff (KAN-112).
      case SUCCEEDED -> Outcome.LEFT;
      // A webhook already said the payment ended unpaid.
      case CANCELED -> cancel(order);
      default -> ask(order, payment);
    };
  }

  private Outcome ask(PayableOrder order, Payment payment) {
    Optional<Intent> found = stripe.retrieve(order.locationId(), payment.getExternalId());
    if (found.isEmpty()) {
      // The location's Stripe account no longer has the payment, such as after the location moved
      // to another account, so whether the customer paid is unknown: the order is left for staff.
      return Outcome.LEFT;
    }
    Intent intent = found.get();
    return switch (intent.status()) {
      case SUCCEEDED -> recover(order, intent);
      case PROCESSING, REQUIRES_CAPTURE -> Outcome.LEFT;
      case CANCELED -> {
        settlement.settle(intent.payment());
        yield cancel(order);
      }
      default -> {
        Intent cancelled = stripe.cancel(order.locationId(), payment.getExternalId());
        settlement.settle(cancelled.payment());
        yield cancelled.status() == PaymentStatus.CANCELED ? cancel(order) : Outcome.LEFT;
      }
    };
  }

  /**
   * Records a payment the provider says succeeded and starts preparing the order, both in one
   * transaction. Only a payment that matches the order and marks it paid moves it; a flagged or
   * already settled payment leaves it alone, so a repeat run or a webhook in between moves nothing.
   */
  private Outcome recover(PayableOrder order, Intent intent) {
    Boolean moved =
        transactions.execute(status ->
            settlement.settle(intent.payment()) == Settlement.PAID
                && orders.startPreparingPaid(order.id(), RECOVERED));
    return Boolean.TRUE.equals(moved) ? Outcome.RECOVERED : Outcome.LEFT;
  }

  private Outcome cancel(PayableOrder order) {
    Boolean cancelled =
        transactions.execute(status -> {
          boolean done = orders.cancelUnpaid(order.id(), NEVER_PAID);
          if (done) {
            coupons.release(order.id());
          }
          return done;
        });
    return Boolean.TRUE.equals(cancelled) ? Outcome.CANCELLED : Outcome.LEFT;
  }

  /** How the sweep ended for one order. */
  public enum Outcome {
    /** Cancelled for non-payment. */
    CANCELLED,
    /** The payment had succeeded; the order is now paid and being prepared. */
    RECOVERED,
    /** Left as it was: the payment is going through, or staff must look. */
    LEFT,
    /** Not checked this run, because its location's provider did not answer. */
    SKIPPED;

    String tag() {
      return name().toLowerCase(Locale.ROOT);
    }
  }
}
