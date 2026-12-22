package dev.manish.dishpatch.payment.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.RefundRepository;
import dev.manish.dishpatch.pricing.RefundErrorCode;
import dev.manish.dishpatch.pricing.RefundPricing;
import dev.manish.dishpatch.pricing.RefundQuote;
import dev.manish.dishpatch.pricing.RefundableOrder;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.idempotency.IdempotentOperation;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequests;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Staff preview, ask for and list refunds of card-paid orders (KAN-117). Managers refund orders at
 * the locations they manage, owners anywhere, and a manager's refunds above their cumulative limit
 * (per order and per UTC day, KAN-254) need an owner. A request carries an idempotency key, is
 * checked again against what is left on the order (counting refunds still waiting on the provider),
 * recorded as pending and audited, and a worker task sends it to the provider with its own
 * idempotency key, all in one transaction.
 */
@Service
@EnableConfigurationProperties(RefundProperties.class)
public class RefundRequests {

  /** No order has anywhere near this many refunds. */
  static final int MAX_REFUNDS = 200;

  private final PayableOrders orders;
  private final PaymentRepository payments;
  private final RefundRepository refunds;
  private final RefundPricing pricing;
  private final RefundProperties properties;
  private final IdempotentRequests idempotentRequests;
  private final SchedulerClient scheduler;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param orders reads orders
   * @param payments reads the order's payment
   * @param refunds reads and saves refunds
   * @param pricing works out refund amounts
   * @param properties the managers' limit
   * @param idempotentRequests answers retried requests
   * @param scheduler schedules the send to the provider
   * @param events publishes audit events
   * @param clock when the send is due
   */
  @SuppressWarnings("checkstyle:ParameterNumber") // each collaborator is a separate concern
  RefundRequests(
      PayableOrders orders,
      PaymentRepository payments,
      RefundRepository refunds,
      RefundPricing pricing,
      RefundProperties properties,
      IdempotentRequests idempotentRequests,
      SchedulerClient scheduler,
      ApplicationEventPublisher events,
      Clock clock) {
    this.orders = orders;
    this.payments = payments;
    this.refunds = refunds;
    this.pricing = pricing;
    this.properties = properties;
    this.idempotentRequests = idempotentRequests;
    this.scheduler = scheduler;
    this.events = events;
    this.clock = clock;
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
    RefundQuote quote = price(ask, refundable(orderId));
    return new RefundPreview(quote, needsOwner(orderId, quote, staff));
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
    IdempotentRequest request =
        IdempotentRequest.of(
            IdempotentOperation.REFUND_ORDER,
            staff.userId().toString(),
            idempotencyKey,
            new RequestBody(orderId, ask, reason));
    return idempotentRequests.run(
        request, HttpStatus.ACCEPTED, RefundView.class, () -> record(orderId, ask, reason, staff));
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
    PayableOrder order = order(orderId, staff);
    RefundableOrder stored = orders.refundable(orderId).orElseThrow(RefundRequests::notFound);
    List<Refund> all =
        refunds.findByOrderIdOrderByCreatedAtAscIdAsc(orderId, Limit.of(MAX_REFUNDS));
    Money pending = Money.zero(order.total().currency());
    for (Refund refund : all) {
      if (refund.getStatus() == RefundStatus.PENDING) {
        pending = pending.plus(refund.getAmount());
      }
    }
    return new RefundSummary(
        stored.total(),
        stored.refunded(),
        pending,
        withPending(stored, all).remaining(),
        all.stream().map(RefundView::of).toList());
  }

  private RefundView record(UUID orderId, RefundAsk ask, String reason, StaffMember staff) {
    PayableOrder order = order(orderId, staff);
    Payment payment =
        paidPayment(
            order,
            payments
                .findFirstByOrderIdAndStatusOrderByAttemptDesc(orderId, PaymentStatus.SUCCEEDED)
                .orElse(null));
    RefundQuote quote = price(ask, refundable(orderId));
    if (needsOwner(orderId, quote, staff)) {
      throw new DomainException(
          PaymentErrorCode.REFUND_NEEDS_OWNER,
          "Refunds above this amount need an owner. Ask an owner to give it back.");
    }
    Refund refund =
        refunds.saveAndFlush(
            Refund.request(
                payment,
                ask.kind(),
                new Refund.Request(
                    quote.amount(),
                    quote.units(),
                    quote.paidBackInFull(),
                    reason,
                    staff.userId())));
    RefundSubmitTask task = RefundSubmitTask.of(refund.getId());
    scheduler.scheduleIfNotExists(
        RefundSubmitTask.TASK
            .instance(refund.getId().toString())
            .data(task)
            .scheduledTo(clock.instant()));
    if (staff.everyLocation()
        && quote.amount().amount().compareTo(properties.ownerApprovalAbove()) > 0) {
      // An owner giving back more than a manager may is an override of the limit (KAN-254).
      events.publishEvent(
          new AuditEvent(
              "REFUND_OWNER_OVERRIDE",
              AuditEvent.Outcome.SUCCESS,
              staff.userId(),
              "refund",
              refund.getId().toString()));
    }
    events.publishEvent(
        new AuditEvent(
            "REFUND_REQUESTED",
            AuditEvent.Outcome.SUCCESS,
            staff.userId(),
            "refund",
            refund.getId().toString()));
    return RefundView.of(refund);
  }

  private PayableOrder order(UUID orderId, StaffMember staff) {
    return orders
        .find(orderId)
        .filter(order -> staff.worksAt(order.locationId()))
        .orElseThrow(RefundRequests::notFound);
  }

  private static Payment paidPayment(PayableOrder order, Payment payment) {
    if (!order.payableOnline()
        || order.awaitingPayment()
        || payment == null
        || payment.getStatus() != PaymentStatus.SUCCEEDED) {
      throw new DomainException(
          PaymentErrorCode.REFUND_NOT_REFUNDABLE,
          "Only an order paid by card can be refunded here; cash goes back in person.");
    }
    return payment;
  }

  /** The order as stored, with refunds still waiting on the provider counted as given back. */
  private RefundableOrder refundable(UUID orderId) {
    RefundableOrder stored = orders.refundable(orderId).orElseThrow(RefundRequests::notFound);
    return withPending(
        stored, refunds.findByOrderIdOrderByCreatedAtAscIdAsc(orderId, Limit.of(MAX_REFUNDS)));
  }

  private static RefundableOrder withPending(RefundableOrder stored, List<Refund> all) {
    Money refunded = stored.refunded();
    Map<UUID, Integer> units = new HashMap<>();
    for (Refund refund : all) {
      if (refund.getStatus() == RefundStatus.PENDING) {
        refunded = refunded.plus(refund.getAmount());
        refund.getUnits().forEach((line, count) -> units.merge(line, count, Integer::sum));
      }
    }
    return new RefundableOrder(
        stored.subtotal(),
        stored.tax(),
        stored.discount(),
        stored.total(),
        refunded,
        stored.lines().stream()
            .map(line ->
                new RefundableOrder.Line(
                    line.lineId(),
                    line.unitPrice(),
                    line.quantity(),
                    line.refundedUnits() + units.getOrDefault(line.lineId(), 0)))
            .toList());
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
    };
  }

  /**
   * Whether this refund needs an owner: the manager's pending and succeeded refunds count towards
   * the limit both on this order and across the current UTC day, so splitting one refund into many
   * cannot defeat it (KAN-254). Failed refunds gave nothing back and do not count. The per-order
   * check runs under the payment lock a request already holds; two requests on different orders at
   * the same moment can both pass the day check, which the audit log shows.
   */
  private boolean needsOwner(UUID orderId, RefundQuote quote, StaffMember staff) {
    if (staff.everyLocation()) {
      return false;
    }
    List<RefundStatus> counted = List.of(RefundStatus.PENDING, RefundStatus.SUCCEEDED);
    LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    Instant dayStart = today.atStartOfDay(ZoneOffset.UTC).toInstant();
    Instant dayEnd = today.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
    BigDecimal alreadyToday =
        refunds.sumRequestedBetween(staff.userId(), counted, dayStart, dayEnd);
    BigDecimal alreadyOnOrder = refunds.sumRequestedForOrder(orderId, staff.userId(), counted);
    BigDecimal already = alreadyToday.max(alreadyOnOrder);
    return already.add(quote.amount().amount()).compareTo(properties.ownerApprovalAbove()) > 0;
  }

  private static DomainException notFound() {
    return new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order.");
  }

  /** What the idempotency key's request hash covers. */
  private record RequestBody(UUID orderId, RefundAsk ask, String reason) {}
}
