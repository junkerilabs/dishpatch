package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.order.TillOrder;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.application.TillPayments.Owed;
import dev.manish.dishpatch.payment.domain.CardReader;
import dev.manish.dishpatch.payment.domain.CardReader.Asking;
import dev.manish.dishpatch.payment.domain.CardReader.Progress;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents.Intent;
import dev.manish.dishpatch.payment.infrastructure.StripePaymentIntents.NewIntent;
import dev.manish.dishpatch.payment.infrastructure.StripeReaders;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.idempotency.IdempotentOperation;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.tenancy.TenantContext;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Charges a guest's card on a reader at the till (KAN-374), for an order or a part of it.
 *
 * <p>Stripe alone says where a payment stands. The till asks here how it goes, and each answer
 * comes from the reader and the payment at Stripe, so a till, a reader or this server that restarts
 * halfway finds the payment as it is. Nothing is charged twice: an order waits for one card at a
 * time, the payment is saved before the reader hears of it, a declined card tries the same payment
 * again, and a payment ends only once Stripe says that it did.
 *
 * <p>Stripe is never called while a transaction holds the order.
 */
@Service
@EnableConfigurationProperties(ReaderPaymentProperties.class)
public class ReaderPayments {

  /** The flag on a payment that Stripe no longer has. */
  static final String MISSING_AT_STRIPE =
      """
      Stripe no longer has this payment of a card reader, so whether the guest paid is unknown; \
      check the restaurant's Stripe account.\
      """;

  private static final Logger LOG = LoggerFactory.getLogger(ReaderPayments.class);

  private final TillPayments till;
  private final PayableOrders orders;
  private final PaymentRepository payments;
  private final CardReaders cardReaders;
  private final StripeReaders readers;
  private final StripePaymentIntents intents;
  private final PaymentSettlement settlement;
  private final ReaderPaymentProperties properties;
  private final Clock clock;
  private final TransactionTemplate transactions;

  /**
   * Creates the service.
   *
   * @param till works out what the guest pays
   * @param orders reads orders
   * @param payments reads and saves payments
   * @param cardReaders finds the location's readers
   * @param readers asks the readers
   * @param intents creates, reads and cancels Stripe's payments
   * @param settlement records what Stripe says on the order
   * @param properties how long a guest has
   * @param clock dates flags and tells how long a payment waits
   * @param transactionManager runs each step in its own transaction
   */
  @SuppressWarnings("checkstyle:ParameterNumber") // each collaborator is a separate concern
  ReaderPayments(
      TillPayments till,
      PayableOrders orders,
      PaymentRepository payments,
      CardReaders cardReaders,
      StripeReaders readers,
      StripePaymentIntents intents,
      PaymentSettlement settlement,
      ReaderPaymentProperties properties,
      Clock clock,
      PlatformTransactionManager transactionManager) {
    this.till = till;
    this.orders = orders;
    this.payments = payments;
    this.cardReaders = cardReaders;
    this.readers = readers;
    this.intents = intents;
    this.settlement = settlement;
    this.properties = properties;
    this.clock = clock;
    this.transactions = new TransactionTemplate(transactionManager);
  }

  /**
   * Asks a guest for their card. The same request sent again finds the payment of the first one.
   *
   * @param orderId the order
   * @param ask what the guest pays and on which reader
   * @param staff who takes it, at a till
   * @param idempotencyKey the till's key for this request
   * @return the payment, which mostly still waits for the card
   * @throws DomainException with {@link PaymentErrorCode#CARD_READER_NOT_FOUND}, {@link
   *     PaymentErrorCode#CARD_READER_OFFLINE}, {@link PaymentErrorCode#CARD_READER_BUSY}, {@link
   *     PaymentErrorCode#PAYMENT_IN_PROGRESS}, {@link PaymentErrorCode#PAYMENTS_NOT_CONFIGURED},
   *     {@link PaymentErrorCode#PAYMENT_AMOUNT_TOO_SMALL}, {@link
   *     PaymentErrorCode#PAYMENT_PROVIDER_FAILED} or as {@link TillPayments#take} does
   */
  public ReaderPayment start(
      UUID orderId, Ask ask, StaffMember staff, @Nullable String idempotencyKey) {
    String key =
        IdempotentRequest.of(
                IdempotentOperation.CREATE_PAYMENT, staff.userId().toString(), idempotencyKey, ask)
            .key();
    Optional<Payment> before = payments.findByOrderIdAndRequestKey(orderId, key);
    if (before.isPresent()) {
      return look(mine(orderId, before.get().getId(), staff));
    }
    final Owed owed = till.owed(orderId, ask.amount(), ask.items(), ask.due(), staff);
    CardReader reader = cardReaders.require(owed.locationId(), ask.readerId());
    if (!reader.online()) {
      throw offline();
    }
    PayableOrder order = orders.find(orderId).orElseThrow();
    Intent intent =
        intents.createForReader(
            new NewIntent(
                TenantContext.require(),
                orderId,
                owed.locationId(),
                order.orderNumber(),
                owed.amount(),
                platformFee(owed),
                false),
            // The amount belongs to it: after a change of the order it is another payment.
            "order-%s-reader-%s-%d".formatted(orderId, key, owed.amount().minorUnits()));
    Payment saved;
    try {
      saved = transactions.execute(status -> save(orderId, ask, owed, intent, key, staff));
    } catch (DomainException refused) {
      // The same press sent twice at once: the other one has the payment.
      Optional<Payment> other = payments.findByOrderIdAndRequestKey(orderId, key);
      if (other.isPresent()) {
        return look(other.get());
      }
      // No reader heard of it, so nobody can pay it: this only tidies up.
      cancelQuietly(owed.locationId(), intent.id());
      throw refused;
    }
    return askReader(Objects.requireNonNull(saved), ask.askTip(), true);
  }

  /**
   * How a payment goes, from the reader and Stripe.
   *
   * @param orderId the order
   * @param paymentId the payment
   * @param staff who asks, at a till
   * @return the payment
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     PlatformErrorCode#NOT_FOUND} or {@link PaymentErrorCode#PAYMENT_PROVIDER_FAILED}
   */
  public ReaderPayment find(UUID orderId, UUID paymentId, StaffMember staff) {
    return look(mine(orderId, paymentId, staff));
  }

  /**
   * The payment of an order that still waits for a card, for a till that was restarted or another
   * till.
   *
   * @param orderId the order
   * @param staff who asks, at a till
   * @return the payment, or nothing when none waits
   * @throws DomainException as {@link #find} does
   */
  public List<ReaderPayment> waiting(UUID orderId, StaffMember staff) {
    order(orderId, staff);
    return payments.findOnReader(orderId).map(this::look).stream().toList();
  }

  /**
   * Asks for a card again, after a declined one, after the guest pressed cancel, or when the reader
   * lost its connection. It is the same payment, so it can be charged only once.
   *
   * @param orderId the order
   * @param paymentId the payment
   * @param askTip whether the guest is asked for a tip first
   * @param staff who asks, at a till
   * @return the payment
   * @throws DomainException with {@link PaymentErrorCode#CARD_READER_OFFLINE}, {@link
   *     PaymentErrorCode#CARD_READER_BUSY} or as {@link #find} does
   */
  public ReaderPayment again(UUID orderId, UUID paymentId, boolean askTip, StaffMember staff) {
    Payment payment = mine(orderId, paymentId, staff);
    ReaderPayment now = look(payment);
    return now.state().asksAgain() ? askReader(payment, askTip, false) : now;
  }

  /**
   * Ends a payment that the guest doesn't make: they walked away, or pay another way. A card that
   * was charged at that very moment stays charged, and the answer says so.
   *
   * @param orderId the order
   * @param paymentId the payment
   * @param staff who ends it, at a till
   * @return the payment as it is now
   * @throws DomainException as {@link #find} does
   */
  public ReaderPayment cancel(UUID orderId, UUID paymentId, StaffMember staff) {
    Payment payment = mine(orderId, paymentId, staff);
    end(payment);
    return look(reread(payment));
  }

  /**
   * Ends the payments that nobody finished: the till was switched off, or staff forgot. One whose
   * card was charged, and whose news never came, pays its order.
   *
   * @return how many it ended or settled
   */
  public int endForgotten() {
    List<UUID> left =
        payments.findLeftOnReaders(
            clock.instant().minus(properties.endAfter()), Limit.of(properties.batchSize()));
    int ended = 0;
    for (UUID id : left) {
      try {
        end(payments.findById(id).orElseThrow());
        ended++;
      } catch (DomainException notNow) {
        LOG.warn("Payment {} on a card reader could not be ended; the next run tries", id);
      }
    }
    return ended;
  }

  /**
   * Ends one payment at the reader and at Stripe, and records what Stripe says about it.
   *
   * @param payment the payment
   * @throws DomainException with {@link PaymentErrorCode#PAYMENT_PROVIDER_FAILED} when Stripe did
   *     not answer, so the payment is still open
   */
  void end(Payment payment) {
    if (payment.getStatus().isTerminal()) {
      return;
    }
    UUID location = payment.getLocationId();
    Optional<Intent> intent = intents.retrieveWithCard(location, payment.getExternalId());
    if (intent.isEmpty()) {
      endMissing(payment.getId());
      return;
    }
    if (isSettled(intent.get())) {
      settlement.settle(intent.get().payment());
      return;
    }
    if (asking(payment).filter(asked -> asked.progress() == Progress.IN_PROGRESS).isPresent()) {
      readers.stop(location, payment.getCardReaderId().orElseThrow());
    }
    Intent ended;
    try {
      ended = intents.cancel(location, payment.getExternalId());
    } catch (DomainException notCancelled) {
      // The card was charged meanwhile, or is being charged now.
      ended =
          intents
              .retrieve(location, payment.getExternalId())
              .filter(now -> isSettled(now) || now.status() == PaymentStatus.PROCESSING)
              .orElseThrow(() -> notCancelled);
    }
    settlement.settle(ended.payment());
  }

  private Payment save(
      UUID orderId, Ask ask, Owed asked, Intent intent, String key, StaffMember staff) {
    // The order may have changed while Stripe answered.
    Owed owed = till.owed(orderId, ask.amount(), ask.items(), ask.due(), staff);
    if (!owed.amount().equals(asked.amount())) {
      throw new DomainException(
          PaymentErrorCode.ORDER_DUE_CHANGED,
          "The order was changed just now. Look at it again before you take the card.");
    }
    Payment payment =
        Payment.onReader(
                orderId,
                owed.locationId(),
                intent.id(),
                owed.amount(),
                platformFee(owed),
                new Payment.OnReader(ask.readerId(), key),
                staff.userId(),
                staff.till().orElseThrow())
            .asPart(owed.attempt(), ask.items())
            .collectedBy(intents.accountId(owed.locationId()));
    try {
      return payments.saveAndFlush(payment);
    } catch (DataIntegrityViolationException e) {
      if (UniqueConstraints.violates(e, "uq_payments_tenant_id_card_reader_id_open")) {
        throw StripeReaders.busy();
      }
      throw e;
    }
  }

  /**
   * What the platform takes of a payment at the till: nothing, until Dishpatch decides that it does
   * (KAN-378). A fee set here reaches Stripe and the payment's record.
   */
  private static Money platformFee(Owed owed) {
    return Money.zero(owed.amount().currency());
  }

  private ReaderPayment askReader(Payment payment, boolean askTip, boolean first) {
    try {
      readers.ask(
          payment.getLocationId(),
          payment.getCardReaderId().orElseThrow(),
          payment.getExternalId(),
          askTip);
    } catch (DomainException refused) {
      if (first) {
        // The reader never showed it, so staff start afresh once it is back.
        end(payment);
      }
      throw refused;
    }
    return look(payment);
  }

  private ReaderPayment look(Payment payment) {
    if (payment.getStatus().isTerminal()) {
      return view(payment, ended(payment), "");
    }
    // The reader first: what it says can only be older than what the payment itself says next.
    Optional<CardReader> reader =
        readers.find(payment.getLocationId(), payment.getCardReaderId().orElseThrow());
    Optional<Asking> asking = reader.flatMap(CardReader::asking).filter(isAbout(payment));
    boolean online = reader.filter(CardReader::online).isPresent();
    if (online && asking.filter(now -> now.progress() == Progress.IN_PROGRESS).isPresent()) {
      return view(payment, State.WAITING, "");
    }
    Optional<Intent> intent =
        intents.retrieveWithCard(payment.getLocationId(), payment.getExternalId());
    if (intent.isEmpty()) {
      endMissing(payment.getId());
      Payment latest = reread(payment);
      return view(latest, ended(latest), "");
    }
    if (isSettled(intent.get())) {
      settlement.settle(intent.get().payment());
      Payment latest = reread(payment);
      return view(latest, ended(latest), "");
    }
    if (intent.get().status() == PaymentStatus.PROCESSING) {
      return view(payment, State.WAITING, "");
    }
    if (!online) {
      return view(payment, State.READER_OFFLINE, "");
    }
    if (asking.isEmpty()) {
      return view(payment, State.NOT_ON_READER, "");
    }
    Asking failed = asking.get();
    if (failed.endedByGuest()) {
      return view(payment, State.GUEST_CANCELLED, "");
    }
    if (failed.lostConnection()) {
      return view(payment, State.NOT_ON_READER, "");
    }
    return failed.progress() == Progress.FAILED
        ? view(payment, State.DECLINED, failed.failureMessage())
        : view(payment, State.WAITING, "");
  }

  private Optional<Asking> asking(Payment payment) {
    return readers
        .find(payment.getLocationId(), payment.getCardReaderId().orElseThrow())
        .flatMap(CardReader::asking)
        .filter(isAbout(payment));
  }

  private static Predicate<Asking> isAbout(Payment payment) {
    return asking -> asking.paymentId().equals(payment.getExternalId());
  }

  private static boolean isSettled(Intent intent) {
    return intent.status().isTerminal();
  }

  private static State ended(Payment payment) {
    return payment.getStatus() == PaymentStatus.SUCCEEDED ? State.APPROVED : State.CANCELLED;
  }

  private ReaderPayment view(Payment payment, State state, String message) {
    TillOrder order = orders.findForTill(payment.getOrderId()).orElseThrow();
    return new ReaderPayment(
        payment.getId(),
        payment.getOrderId(),
        payment.getCardReaderId().orElseThrow(),
        state,
        message.isEmpty() ? null : message,
        payment.getAmount().amount(),
        payment.getTip().amount(),
        payment.getAmount().currency().getCurrencyCode(),
        payment.getReference().orElse(null),
        payment.getCreatedAt(),
        order.total().amount(),
        order.due().amount());
  }

  private Payment reread(Payment payment) {
    return payments.findById(payment.getId()).orElseThrow();
  }

  private void endMissing(UUID paymentId) {
    LOG.warn("Stripe has no payment for {} on a card reader; flagged for staff", paymentId);
    transactions.executeWithoutResult(status -> {
      Payment payment = payments.findById(paymentId).orElseThrow();
      payment.update(PaymentStatus.CANCELED);
      payment.flag(MISSING_AT_STRIPE, clock.instant());
      payments.saveAndFlush(payment);
    });
  }

  private void cancelQuietly(UUID locationId, String intentId) {
    try {
      intents.cancel(locationId, intentId);
    } catch (DomainException left) {
      LOG.info("Payment {}, which no reader heard of, was left open at Stripe", intentId);
    }
  }

  private Payment mine(UUID orderId, UUID paymentId, StaffMember staff) {
    order(orderId, staff);
    return payments
        .findById(paymentId)
        .filter(payment -> payment.getOrderId().equals(orderId) && payment.isOnReader())
        .orElseThrow(() ->
            new DomainException(PlatformErrorCode.NOT_FOUND, "No such payment on a card reader."));
  }

  private PayableOrder order(UUID orderId, StaffMember staff) {
    return orders
        .find(orderId)
        .filter(order -> staff.worksAt(order.locationId()))
        .orElseThrow(() -> new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order."));
  }

  private static DomainException offline() {
    return new DomainException(
        PaymentErrorCode.CARD_READER_OFFLINE,
        "The card reader is offline. Check its power and its internet.");
  }

  /**
   * What a guest pays, and where.
   *
   * @param readerId the reader
   * @param amount how much of the order, without a tip; {@code null} for all that is left or for
   *     {@code items}
   * @param items the units per order line that the guest pays for; empty for an amount
   * @param due what the till showed as left to pay, or {@code null} not to check it
   * @param askTip whether the reader asks for a tip first
   */
  public record Ask(
      String readerId,
      @Nullable BigDecimal amount,
      Map<UUID, Integer> items,
      @Nullable BigDecimal due,
      boolean askTip) {

    /** Copies the items. */
    public Ask {
      Objects.requireNonNull(readerId, "readerId");
      items = Map.copyOf(items);
    }
  }

  /** Where a payment on a reader stands. */
  public enum State {
    /** The reader asks for the card, or charges it. */
    WAITING(false),
    /** The card was charged. */
    APPROVED(false),
    /** The card was declined. The guest can try another one. */
    DECLINED(true),
    /** The guest pressed cancel on the reader. */
    GUEST_CANCELLED(true),
    /** Stripe doesn't hear from the reader. */
    READER_OFFLINE(true),
    /** The reader shows something else, such as after it was restarted. */
    NOT_ON_READER(true),
    /** It ended and nothing was charged. */
    CANCELLED(false);

    private final boolean asksAgain;

    State(boolean asksAgain) {
      this.asksAgain = asksAgain;
    }

    boolean asksAgain() {
      return asksAgain;
    }
  }

  /**
   * A payment on a card reader.
   *
   * @param id the payment
   * @param orderId the order
   * @param readerId the reader
   * @param state where it stands
   * @param message why the card was declined, in Stripe's words; absent otherwise
   * @param amount what the guest pays, with the tip once it was charged
   * @param tip the tip that the guest added on the reader
   * @param currency the amounts' currency
   * @param card the card's brand and last four digits, once known
   * @param startedAt when staff started it
   * @param total what the order comes to now
   * @param due what is still to be paid of it
   */
  public record ReaderPayment(
      UUID id,
      UUID orderId,
      String readerId,
      State state,
      @Nullable String message,
      BigDecimal amount,
      BigDecimal tip,
      String currency,
      @Nullable String card,
      Instant startedAt,
      BigDecimal total,
      BigDecimal due) {}
}
