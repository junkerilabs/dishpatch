package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.order.OrderCanceller;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.DrawerSession;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentProvider;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.RefundKind;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.RefundRepository;
import dev.manish.dishpatch.pricing.RefundErrorCode;
import dev.manish.dishpatch.pricing.RefundPricing;
import dev.manish.dishpatch.pricing.RefundQuote;
import dev.manish.dishpatch.pricing.RefundableOrder;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.idempotency.IdempotentOperation;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequests;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.security.StaffMemberLock;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Staff preview, ask for and list refunds of orders paid by card (KAN-117) or in cash at a till
 * (KAN-375). Managers refund orders at the locations they manage, owners anywhere, and a manager's
 * refunds above their cumulative limit (per order and per UTC day, KAN-254) need an owner. A
 * request carries an idempotency key, is checked again against what is left on the order (counting
 * refunds still waiting on the provider), recorded as pending and audited, and a worker task sends
 * it to the provider with its own idempotency key, all in one transaction.
 */
@Service
@EnableConfigurationProperties(RefundProperties.class)
public class RefundRequests {

  /** The most refunds a summary lists; the totals are summed in the database, never cut short. */
  static final int MAX_REFUNDS = 200;

  /** The reason kept with the refund a cancellation sets off (KAN-253). */
  static final String CANCELLED_REASON = "The order was cancelled, so its card payment goes back.";

  private final PayableOrders orders;
  private final PaymentRepository payments;
  private final RefundRepository refunds;
  private final RefundPricing pricing;
  private final RefundProperties properties;
  private final IdempotentRequests idempotentRequests;
  private final StaffMemberLock staffLock;
  private final GivenBackToday givenBack;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param orders reads orders
   * @param payments reads the order's payment
   * @param refunds reads and saves refunds
   * @param pricing works out refund amounts
   * @param properties the managers' limit
   * @param idempotentRequests answers retried requests
   * @param staffLock locks a manager while their cumulative refund total is read (KAN-254)
   * @param givenBack what a manager gave back today, for gift cards too
   * @param events publishes the recorded refunds and audit events
   */
  @SuppressWarnings("checkstyle:ParameterNumber") // each collaborator is a separate concern
  RefundRequests(
      PayableOrders orders,
      PaymentRepository payments,
      RefundRepository refunds,
      RefundPricing pricing,
      RefundProperties properties,
      IdempotentRequests idempotentRequests,
      StaffMemberLock staffLock,
      GivenBackToday givenBack,
      ApplicationEventPublisher events) {
    this.orders = orders;
    this.payments = payments;
    this.refunds = refunds;
    this.pricing = pricing;
    this.properties = properties;
    this.idempotentRequests = idempotentRequests;
    this.staffLock = staffLock;
    this.givenBack = givenBack;
    this.events = events;
  }

  /**
   * Works out a refund without asking for it.
   *
   * @param orderId the order
   * @param ask what to refund
   * @param staff who is asking
   * @return what would go back and whether only an owner may ask for it
   */
  @Transactional(readOnly = true)
  public RefundPreview quote(UUID orderId, RefundAsk ask, StaffMember staff) {
    PayableOrder order = order(orderId, staff);
    // The same payment a request would refund, read without the request's lock.
    paidPayment(
        order,
        payments
            .readFirstByOrderIdAndStatusOrderByAttemptDesc(orderId, PaymentStatus.SUCCEEDED)
            .orElse(null));
    RefundableOrder amounts = refundable(orderId);
    RefundQuote quote =
        ask.paymentId() == null
            ? price(ask, amounts)
            : priceOn(named(paidAtTill(orderId), ask.paymentId()), ask, amounts);
    return new RefundPreview(quote, needsOwner(orderId, quote.amount(), staff));
  }

  /**
   * Asks for a refund. A retry with the same idempotency key gets the first answer back.
   *
   * @param orderId the order
   * @param ask what to refund
   * @param reason why, kept with the refund
   * @param staff who is asking
   * @param idempotencyKey the client's key for this request
   * @return the pending refund, as first answered
   */
  @Transactional
  public IdempotentResponse<RefundView> request(
      UUID orderId, RefundAsk ask, String reason, StaffMember staff, String idempotencyKey) {
    return request(orderId, ask, reason, staff, idempotencyKey, Way.ONLINE);
  }

  private IdempotentResponse<RefundView> request(
      UUID orderId,
      RefundAsk ask,
      String reason,
      StaffMember staff,
      String idempotencyKey,
      Way way) {
    IdempotentRequest request =
        IdempotentRequest.of(
            IdempotentOperation.REFUND_ORDER,
            staff.userId().toString(),
            idempotencyKey,
            new RequestBody(orderId, ask, reason));
    return idempotentRequests.run(
        request,
        HttpStatus.ACCEPTED,
        RefundView.class,
        () -> RefundView.of(record(orderId, ask, reason, staff, way)));
  }

  /**
   * As {@link #request}, asked for at a till and only for a payment on a card reader (KAN-374).
   *
   * @param orderId the order
   * @param ask what to give back
   * @param reason why, kept with the refund
   * @param staff the manager or owner, at a till
   * @param idempotencyKey the client's key for this request
   * @return the pending refund, as first answered
   */
  @Transactional
  public IdempotentResponse<RefundView> requestToReaderCard(
      UUID orderId, RefundAsk ask, String reason, StaffMember staff, String idempotencyKey) {
    return request(orderId, ask, reason, staff, idempotencyKey, Way.READER);
  }

  /**
   * Records cash that a manager or an owner gives back at a till (KAN-375), by the same rules as
   * any refund. Runs in the caller's transaction, which settles it.
   *
   * @param orderId the order, paid in cash
   * @param ask what to give back
   * @param reason why, kept with the refund
   * @param staff who gives it back
   * @param drawer the open drawer it comes out of, locked
   * @return the refund, saved and pending
   */
  @Transactional(propagation = Propagation.MANDATORY)
  Refund recordInCash(
      UUID orderId, RefundAsk ask, String reason, StaffMember staff, DrawerSession drawer) {
    return record(
        orderId,
        ask,
        reason,
        staff,
        new Way(
            provider -> provider == PaymentProvider.CASH,
            (payment, request) -> Refund.inCash(payment, ask.kind(), request, drawer)));
  }

  /**
   * Records money that a manager or an owner gave back on the restaurant's own card machine, or
   * that a delivery service gave back, by the same rules as any refund. Runs in the caller's
   * transaction, which settles it.
   *
   * @param orderId the order, paid in one of these ways
   * @param paidWith which ways the caller gives money back for
   * @param ask what was given back
   * @param reason why, kept with the refund
   * @param staff who gave it back, or records it
   * @param deviceId the paired till they record it on
   * @return the refund, saved and pending
   */
  @Transactional(propagation = Propagation.MANDATORY)
  Refund recordOutsideDrawer(
      UUID orderId,
      Predicate<PaymentProvider> paidWith,
      RefundAsk ask,
      String reason,
      StaffMember staff,
      UUID deviceId) {
    return record(
        orderId,
        ask,
        reason,
        staff,
        new Way(
            paidWith,
            (payment, request) -> Refund.outsideDrawer(payment, ask.kind(), request, deviceId)));
  }

  /**
   * An order's refunds and what is left.
   *
   * @param orderId the order
   * @param staff who is asking
   * @return the summary
   */
  @Transactional(readOnly = true)
  public RefundSummary summary(UUID orderId, StaffMember staff) {
    order(orderId, staff);
    RefundableOrder stored = orders.refundable(orderId).orElseThrow(RefundRequests::notFound);
    List<Refund> listed =
        refunds.findByOrderIdOrderByCreatedAtAscIdAsc(orderId, Limit.of(MAX_REFUNDS));
    RefundableOrder withPending = withPending(orderId, stored);
    return new RefundSummary(
        stored.total(),
        stored.refunded(),
        withPending.refunded().minus(stored.refunded()),
        withPending.remaining(),
        listed.stream().map(RefundView::of).toList());
  }

  /**
   * Gives back everything left on a cancelled card-paid order (KAN-253), as asked by whoever
   * cancelled it, so a customer's money is not held until someone notices. It runs once the order
   * is cancelled and again when a payment arrives after the cancellation; the paid payment is
   * locked and refunds still waiting on the provider count as given back, so the money goes back
   * once however often or concurrently it runs, and alongside any refund staff asked for. The
   * managers' limit does not apply here: cancelling the order is the decision, and the refund only
   * follows it. An order that the guest had already got was checked against the limit when it was
   * cancelled.
   *
   * @param orderId the order
   * @return the refund it asked for, or empty when the order is not a cancelled, card-paid order
   *     with money left, or the system cancelled it, so staff decide
   */
  @Transactional
  public Optional<RefundView> refundCancelled(UUID orderId) {
    Optional<PayableOrder> found = orders.find(orderId);
    if (found.isEmpty() || !found.get().isCancelled() || !found.get().payableOnline()) {
      return Optional.empty();
    }
    Optional<Payment> paid =
        payments.findFirstByOrderIdAndStatusOrderByAttemptDesc(orderId, PaymentStatus.SUCCEEDED);
    if (paid.isEmpty() || found.get().awaitingPayment()) {
      return Optional.empty();
    }
    RefundableOrder left = refundable(orderId);
    if (!left.remaining().isGreaterThan(Money.zero(left.total().currency()))) {
      return Optional.empty();
    }
    Optional<OrderCanceller> cancelledBy = orders.cancelledBy(orderId);
    if (cancelledBy.isEmpty()) {
      return Optional.empty();
    }
    RefundQuote quote = pricing.full(left);
    return Optional.of(
        RefundView.of(
            save(
                paid.get(),
                RefundKind.FULL,
                new Refund.Request(
                    quote.amount(),
                    quote.units(),
                    quote.paidBackInFull(),
                    CANCELLED_REASON,
                    cancelledBy.get().id(),
                    cancelledBy.get().operator()),
                Way.ONLINE,
                Optional.empty())));
  }

  private Refund record(UUID orderId, RefundAsk ask, String reason, StaffMember staff, Way way) {
    final PayableOrder order = order(orderId, staff);
    if (!order.payableOnline()) {
      requireNothingToGiveBack(orderId);
    }
    Payment latest =
        paidPayment(
            order,
            payments
                .findFirstByOrderIdAndStatusOrderByAttemptDesc(orderId, PaymentStatus.SUCCEEDED)
                .orElse(null));
    RefundableOrder amounts = refundable(orderId);
    List<Payment> several = latest.isOnline() ? List.of() : paidAtTill(orderId);
    Payment payment = latest;
    RefundQuote quote;
    if (several.size() < 2 && ask.paymentId() == null) {
      requireSameWay(way, payment);
      quote = price(ask, amounts);
    } else {
      payment = among(several, ask, way, amounts).orElse(latest);
      requireSameWay(way, payment);
      quote = priceOn(payment, ask, amounts);
    }
    final RefundKind kind =
        ask.kind() == RefundKind.FULL && !quote.paidBackInFull() ? RefundKind.AMOUNT : ask.kind();
    requireWithinLimit(orderId, quote.amount(), staff);
    Refund refund =
        save(
            payment,
            kind,
            new Refund.Request(
                quote.amount(),
                quote.units(),
                quote.paidBackInFull(),
                reason,
                staff.userId(),
                staff.operator()),
            way,
            staff.till());
    if (staff.owner() && overridesLimit(orderId)) {
      // An owner giving back more on this order than a manager may, alone or on top of earlier
      // refunds such as a manager's that hit the limit, overrides it (KAN-254).
      events.publishEvent(
          new AuditEvent(
              "REFUND_OWNER_OVERRIDE",
              AuditEvent.Outcome.SUCCESS,
              staff.userId(),
              "refund",
              refund.getId().toString()));
    }
    return refund;
  }

  /**
   * Records what a guest paid more than the order comes to, or paid and then paid another way: it
   * goes back at a till, by the managers' limit for refunds, and is settled at once, or once Stripe
   * sent it to the card that a guest held to a reader. The caller takes it off the order. Runs in
   * the caller's transaction.
   *
   * @param payment the payment that it goes back on
   * @param amount how much
   * @param reason why, kept with it
   * @param staff the manager or owner who gives it back, at a till
   * @param drawer the open drawer that cash comes out of, locked; {@code null} for any other way
   * @return the record of it
   */
  @Transactional(propagation = Propagation.MANDATORY)
  Refund recordDifference(
      Payment payment,
      Money amount,
      String reason,
      StaffMember staff,
      @Nullable DrawerSession drawer) {
    requireWithinLimit(payment.getOrderId(), amount, staff);
    Refund.Request request =
        new Refund.Request(amount, Map.of(), false, reason, staff.userId(), staff.operator());
    if (payment.isOnReader()) {
      return save(payment, RefundKind.DIFFERENCE, request, Way.ONLINE, staff.till());
    }
    Refund refund =
        drawer == null
            ? Refund.outsideDrawer(
                payment, RefundKind.DIFFERENCE, request, staff.till().orElseThrow())
            : Refund.inCash(payment, RefundKind.DIFFERENCE, request, drawer);
    refund.succeed();
    Refund saved = refunds.saveAndFlush(refund);
    events.publishEvent(
        new AuditEvent(
            "PAYMENT_DIFFERENCE_RETURNED",
            AuditEvent.Outcome.SUCCESS,
            staff.operator() ? null : staff.userId(),
            "refund",
            saved.getId().toString()));
    return saved;
  }

  /**
   * Sends a whole payment on a reader back to its card because its order takes none any more: it
   * was cancelled or refunded while the guest paid. The order never counted the payment, so its
   * refunds don't count this either. Runs in the caller's transaction.
   *
   * @param payment the payment
   */
  @Transactional(propagation = Propagation.MANDATORY)
  void sendBackUncounted(Payment payment) {
    save(
        payment,
        RefundKind.DIFFERENCE,
        new Refund.Request(
            payment.getAmount(),
            Map.of(),
            false,
            CANCELLED_REASON,
            payment.getTakenBy().orElseThrow(),
            false),
        Way.ONLINE,
        payment.getDeviceId());
  }

  /**
   * Gives back what a payment collected that pays for nothing, such as a second one for an order
   * that was paid already. The order never counted it, so its refunds don't count this either. Runs
   * in the caller's transaction.
   *
   * @param payment the payment, which {@link Payment#countsForNothing}
   * @param charged what the card was charged
   * @param reason why, kept with the refund
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void sendBackUncounted(Payment payment, Money charged, String reason) {
    Refund refund = refunds.saveAndFlush(Refund.ofUncounted(payment, charged, reason));
    events.publishEvent(new RefundRecorded(refund.getId()));
    events.publishEvent(
        new AuditEvent(
            "REFUND_REQUESTED",
            AuditEvent.Outcome.SUCCESS,
            null,
            "refund",
            refund.getId().toString()));
  }

  /** An order that comes to less now than the guest paid is settled before it is refunded. */
  private void requireNothingToGiveBack(UUID orderId) {
    Money giveBack = orders.lockForTill(orderId).orElseThrow(RefundRequests::notFound).giveBack();
    if (giveBack.amount().signum() > 0) {
      throw new DomainException(
          PaymentErrorCode.REFUND_NOT_REFUNDABLE,
          "Give the guest the difference of %s first."
              .formatted(giveBack.amount().toPlainString()));
    }
  }

  /** What tills took for an order, the newest first, without what went back whole. */
  private List<Payment> paidAtTill(UUID orderId) {
    return payments.findByOrderIdOrderByAttemptAsc(orderId, Limit.of(MAX_REFUNDS)).stream()
        .filter(payment -> payment.getStatus() == PaymentStatus.SUCCEEDED && !payment.isOnline())
        .filter(payment -> left(payment).amount().signum() > 0)
        .toList()
        .reversed();
  }

  /** Prices a refund that goes back on one of several payments: no more than is left of it. */
  private RefundQuote priceOn(Payment payment, RefundAsk ask, RefundableOrder amounts) {
    Money left = left(payment);
    RefundQuote quote =
        ask.kind() == RefundKind.FULL
                && ask.paymentId() != null
                && amounts.remaining().isGreaterThan(left)
            ? pricing.partial(amounts, left.amount())
            : price(ask, amounts);
    if (quote.amount().isGreaterThan(left)) {
      throw new DomainException(
          RefundErrorCode.REFUND_EXCEEDS_REMAINING,
          "This order was paid in several ways, and only %s is left of this payment. Give the rest"
                  .formatted(left.amount().toPlainString())
              + " back on the others.");
    }
    return quote;
  }

  private static Payment named(List<Payment> several, UUID paymentId) {
    return several.stream()
        .filter(payment -> payment.getId().equals(paymentId))
        .findFirst()
        .orElseThrow(() ->
            new DomainException(
                PaymentErrorCode.REFUND_NOT_REFUNDABLE,
                "Nothing is left to give back of this payment."));
  }

  /**
   * The payment that a refund goes back on: the one it names, or the newest made this way that has
   * enough left.
   */
  private Optional<Payment> among(
      List<Payment> several, RefundAsk ask, Way way, RefundableOrder amounts) {
    if (ask.paymentId() != null) {
      return Optional.of(named(several, ask.paymentId()));
    }
    Money amount = price(ask, amounts).amount();
    List<Payment> sameWay =
        several.stream().filter(payment -> way.paidWith().test(payment.getProvider())).toList();
    return sameWay.stream()
        .filter(payment -> !amount.isGreaterThan(left(payment)))
        .findFirst()
        .or(() -> sameWay.stream().findFirst());
  }

  private Money left(Payment payment) {
    Money amount = payment.getAmount();
    return amount.minus(
        new Money(
            refunds.sumForPayment(
                payment.getId(), List.of(RefundStatus.PENDING, RefundStatus.SUCCEEDED)),
            amount.currency()));
  }

  private static void requireSameWay(Way way, Payment payment) {
    if (!way.paidWith().test(payment.getProvider())) {
      throw new DomainException(
          PaymentErrorCode.REFUND_NOT_REFUNDABLE,
          switch (payment.getProvider()) {
            case CASH -> "The order was paid in cash, so give the cash back at a till.";
            case CARD_MACHINE ->
                "The order was paid on the restaurant's card machine, so give the money back there"
                    + " and record it at a till.";
            case STRIPE, CARD_READER ->
                "The order was paid by card, so the money goes back to the card.";
            case GRUBHUB, DOORDASH, UBER_EATS ->
                "A delivery service was paid for the order, so it gives the money back. Record that"
                    + " at a till.";
            case CUSTOM_TENDER ->
                "The order was paid with the restaurant's own way to pay, so give it back that way"
                    + " and record it at a till.";
            case GIFT_CARD ->
                "The order was paid with a gift card, so the money goes back on the card at a"
                    + " till.";
          });
    }
  }

  /**
   * Refuses a manager more than their limit. Their row is locked before what they already refunded
   * is summed, so two concurrent requests on different orders cannot both pass the daily cap
   * (KAN-254). The lock is held until this transaction commits the refund the next request then
   * counts. A quote only previews the answer, so it sums without the lock.
   */
  private void requireWithinLimit(UUID orderId, Money amount, StaffMember staff) {
    if (!staff.owner()) {
      staffLock.lock(staff.userId());
    }
    if (needsOwner(orderId, amount, staff)) {
      throw new DomainException(
          PaymentErrorCode.REFUND_NEEDS_OWNER,
          "Refunds above this amount need an owner. Ask an owner to give it back.");
    }
  }

  /**
   * Saves a pending refund and audits it; {@link PaymentFollowUps} schedules the send of a card's
   * to the provider in the same transaction, while cash is handed over now. The audit log takes an
   * operator from the request they are signed in to; the refund that follows their cancellation
   * runs without one, as the system's.
   */
  private Refund save(
      Payment payment, RefundKind kind, Refund.Request request, Way way, Optional<UUID> till) {
    Refund asked =
        way.handedOver() == null
            ? Refund.request(payment, kind, request)
            : way.handedOver().apply(payment, request);
    if (payment.isOnReader()) {
      // The till's drawer report counts what went back there, as it does what was taken.
      till.ifPresent(asked::askedForAt);
    }
    Refund refund = refunds.saveAndFlush(asked);
    if (way.handedOver() == null) {
      events.publishEvent(new RefundRecorded(refund.getId()));
    }
    events.publishEvent(
        new AuditEvent(
            "REFUND_REQUESTED",
            AuditEvent.Outcome.SUCCESS,
            request.byOperator() ? null : request.requestedBy(),
            "refund",
            refund.getId().toString()));
    return refund;
  }

  private PayableOrder order(UUID orderId, StaffMember staff) {
    return orders
        .find(orderId)
        .filter(order -> staff.worksAt(order.locationId()))
        .orElseThrow(RefundRequests::notFound);
  }

  private static Payment paidPayment(PayableOrder order, Payment payment) {
    // An order handed over without a till has no payment: nobody recorded where its cash went.
    if (order.awaitingPayment()
        || payment == null
        || payment.getStatus() != PaymentStatus.SUCCEEDED
        || order.payableOnline() != payment.isOnline()) {
      throw new DomainException(
          PaymentErrorCode.REFUND_NOT_REFUNDABLE,
          "Only an order paid by card or at a till can be refunded here.");
    }
    return payment;
  }

  /**
   * The order as stored, with refunds still waiting on the provider counted as given back. The
   * pending totals are summed in the database (KAN-259), so they stay exact however many refunds
   * the order has.
   */
  private RefundableOrder refundable(UUID orderId) {
    return withPending(orderId, orders.refundable(orderId).orElseThrow(RefundRequests::notFound));
  }

  private RefundableOrder withPending(UUID orderId, RefundableOrder stored) {
    Money pending =
        new Money(
            refunds.sumForOrder(orderId, List.of(RefundStatus.PENDING)), stored.total().currency());
    Map<UUID, Long> units =
        refunds.sumUnitsForOrder(orderId, RefundStatus.PENDING).stream()
            .collect(
                Collectors.toMap(
                    RefundRepository.LineUnits::orderLineId, RefundRepository.LineUnits::units));
    return new RefundableOrder(
        stored.subtotal(),
        stored.tax(),
        stored.discount(),
        stored.total(),
        stored.refunded().plus(pending),
        stored.lines().stream()
            .map(line ->
                new RefundableOrder.Line(
                    line.lineId(),
                    line.unitPrice(),
                    line.quantity(),
                    line.refundedUnits() + Math.toIntExact(units.getOrDefault(line.lineId(), 0L)),
                    line.off()))
            .toList(),
        stored.onlineOrderingFee(),
        stored.creditCardSurcharge());
  }

  private RefundQuote price(RefundAsk ask, RefundableOrder order) {
    return switch (ask.kind()) {
      case FULL -> pricing.full(order);
      case AMOUNT -> {
        if (ask.amount() == null) {
          throw new DomainException(
              RefundErrorCode.REFUND_NOT_WHOLE_CENTS, "Ask for a positive amount in whole cents");
        }
        yield pricing.partial(order, ask.amount());
      }
      case ITEMS -> pricing.items(order, ask.items());
      case DIFFERENCE ->
          throw new DomainException(
              PlatformErrorCode.VALIDATION_FAILED,
              "A difference goes back on the payment it was paid with, and is no refund.");
    };
  }

  /**
   * Whether this refund needs an owner: the manager's pending and succeeded refunds count towards
   * the limit both on this order and, with what they paid out of gift cards, across the current UTC
   * day in the order's currency, so splitting one refund into many cannot defeat it (KAN-254).
   * Failed refunds gave nothing back and do not count. A request holds the manager's row lock while
   * this sums, so concurrent requests by one manager count one after the other; a quote previews
   * without the lock.
   */
  private boolean needsOwner(UUID orderId, Money amount, StaffMember staff) {
    if (staff.owner()) {
      return false;
    }
    List<RefundStatus> counted = List.of(RefundStatus.PENDING, RefundStatus.SUCCEEDED);
    BigDecimal alreadyToday = givenBack.by(staff.userId(), amount.currency().getCurrencyCode());
    BigDecimal alreadyOnOrder = refunds.sumRequestedForOrder(orderId, staff.userId(), counted);
    BigDecimal already = alreadyToday.max(alreadyOnOrder);
    return already.add(amount.amount()).compareTo(properties.ownerApprovalAbove()) > 0;
  }

  /**
   * Whether an owner's refund takes this order past the managers' limit, counting everyone's
   * pending and succeeded refunds on it, this one included: the caller has just saved it, and the
   * query flushes it first.
   */
  private boolean overridesLimit(UUID orderId) {
    return refunds
            .sumForOrder(orderId, List.of(RefundStatus.PENDING, RefundStatus.SUCCEEDED))
            .compareTo(properties.ownerApprovalAbove())
        > 0;
  }

  private static DomainException notFound() {
    return new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order.");
  }

  /**
   * How money goes back.
   *
   * @param paidWith only a payment that came in one of these ways goes back this way
   * @param handedOver makes the refund of money that staff hand over at a till, or {@code null} for
   *     one that Stripe sends back
   */
  private record Way(
      Predicate<PaymentProvider> paidWith,
      @Nullable BiFunction<Payment, Refund.Request, Refund> handedOver) {

    private static final Way ONLINE = new Way(PaymentProvider::isThroughStripe, null);
    private static final Way READER =
        new Way(provider -> provider == PaymentProvider.CARD_READER, null);
  }

  /** What the idempotency key's request hash covers. */
  private record RequestBody(UUID orderId, RefundAsk ask, String reason) {}
}
