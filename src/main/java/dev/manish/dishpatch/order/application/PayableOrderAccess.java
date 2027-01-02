package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.OrderCanceller;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderRefunded;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.OrderTender;
import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.order.TillOrder;
import dev.manish.dishpatch.order.TillWay;
import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.order.domain.OrderStatusChange;
import dev.manish.dishpatch.order.domain.PaymentMethod;
import dev.manish.dishpatch.order.domain.PaymentStatus;
import dev.manish.dishpatch.order.infrastructure.OrderRepository;
import dev.manish.dishpatch.order.infrastructure.OrderStatusChangeRepository;
import dev.manish.dishpatch.pricing.CardFunding;
import dev.manish.dishpatch.pricing.CreditCardSurcharge;
import dev.manish.dishpatch.pricing.PriceBreakdown;
import dev.manish.dishpatch.pricing.RefundableOrder;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Answers the payment module's questions about orders and records their payments. */
@Service
class PayableOrderAccess implements PayableOrders {

  private final OrderRepository orders;
  private final OrderStatuses statuses;
  private final OrderStatusChangeRepository history;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the adapter.
   *
   * @param orders reads orders
   * @param statuses records payments
   * @param history reads who cancelled an order
   * @param events publishes refunds
   * @param clock tells whether a later order's kitchen time has come
   */
  PayableOrderAccess(
      OrderRepository orders,
      OrderStatuses statuses,
      OrderStatusChangeRepository history,
      ApplicationEventPublisher events,
      Clock clock) {
    this.orders = orders;
    this.statuses = statuses;
    this.history = history;
    this.events = events;
    this.clock = clock;
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<PayableOrder> find(UUID orderId) {
    return orders.findById(orderId).map(PayableOrderAccess::payable);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<RefundableOrder> refundable(UUID orderId) {
    return orders.findById(orderId).map(PayableOrderAccess::refundableFrom);
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void markPaid(UUID orderId) {
    statuses.recordPaymentReceived(orderId);
  }

  @Override
  @Transactional(readOnly = true)
  public boolean payableAtTill(UUID orderId) {
    return orders.findById(orderId).filter(Order::isPayableAtTill).isPresent();
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void markPaidInCash(UUID orderId) {
    statuses.recordPaidAtTill(orderId, PaymentMethod.CASH_AT_TILL);
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void markPaidWithoutCash(UUID orderId, OrderTender.Type type) {
    if (type == OrderTender.Type.CASH || type == OrderTender.Type.CUSTOM_TENDER) {
      throw new IllegalArgumentException("%s has its own method".formatted(type));
    }
    statuses.recordPaidAtTill(orderId, method(type));
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void markPaidWithCustomTender(UUID orderId, UUID tenderId, String name) {
    statuses.recordPaidWithCustomTender(orderId, tenderId, name);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<TillOrder> findForTill(UUID orderId) {
    return orders.findById(orderId).map(PayableOrderAccess::atTill);
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<TillOrder> lockForTill(UUID orderId) {
    return orders.findLockedById(orderId).map(PayableOrderAccess::atTill);
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public TillOrder recordTillPayment(
      UUID orderId, Money amount, Money tip, Collection<TillWay> ways) {
    return changeAtTill(orderId, ways, order -> order.payPartAtTill(amount, tip));
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public TillOrder recordTillCharge(
      UUID orderId, Money amount, Money tip, Collection<TillWay> ways) {
    return changeAtTill(orderId, ways, order -> order.chargedAtTill(amount, tip));
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public TillOrder recordTillReturn(
      UUID orderId, Money amount, Money tip, Collection<TillWay> ways) {
    return changeAtTill(orderId, ways, order -> order.giveBackAtTill(amount, tip));
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public TillOrder recordTillCorrection(UUID orderId, Money moreTip, Collection<TillWay> ways) {
    return changeAtTill(orderId, ways, order -> order.changeTipAtTill(moreTip));
  }

  private TillOrder changeAtTill(UUID orderId, Collection<TillWay> ways, Consumer<Order> change) {
    Optional<TillWay> only =
        ways.size() == 1 ? Optional.of(ways.iterator().next()) : Optional.empty();
    Optional<PaymentMethod> method =
        ways.isEmpty()
            ? Optional.empty()
            : Optional.of(only.map(way -> method(way.type())).orElse(PaymentMethod.SPLIT));
    return atTill(
        statuses.recordAtTill(
            orderId,
            order -> {
              change.accept(order);
              order.paidWith(
                  method,
                  only.map(TillWay::tenderId).orElse(null),
                  only.map(TillWay::tenderName).orElse(null));
            }));
  }

  private static PaymentMethod method(OrderTender.Type type) {
    return switch (type) {
      case CASH -> PaymentMethod.CASH_AT_TILL;
      case CARD, CARD_READER -> PaymentMethod.CARD_AT_TILL;
      case GRUBHUB -> PaymentMethod.GRUBHUB;
      case DOORDASH -> PaymentMethod.DOORDASH;
      case UBER_EATS -> PaymentMethod.UBER_EATS;
      case CUSTOM_TENDER -> PaymentMethod.CUSTOM_TENDER;
      case GIFT_CARD -> PaymentMethod.GIFT_CARD;
    };
  }

  private static TillOrder atTill(Order order) {
    return new TillOrder(
        order.getId(),
        order.getLocationId(),
        order.isPayableAtTill(),
        order.getPaymentStatus() != PaymentStatus.PENDING
            && order.getPaymentStatus() != PaymentStatus.FAILED,
        order.isSettledAtTillOnly(),
        order.getTotal(),
        order.getHeldAtTill(),
        order.getDue(),
        order.getGiveBack());
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<OrderCanceller> cancelledBy(UUID orderId) {
    // A cancelled order moves no further, so its newest change is the cancellation.
    return history.findByOrderIdOrderByChangedAtDescIdDesc(orderId, Limit.of(1)).stream()
        .filter(change -> change.getToStatus() == OrderStatus.CANCELLED)
        .findFirst()
        .flatMap(PayableOrderAccess::canceller);
  }

  private static Optional<OrderCanceller> canceller(OrderStatusChange change) {
    return change
        .getChangedByOperator()
        .map(operator -> new OrderCanceller(operator, true))
        .or(() ->
            change
                .getApprovedBy()
                .or(change::getChangedBy)
                .map(user -> new OrderCanceller(user, false)));
  }

  @Override
  @Transactional(readOnly = true)
  public List<PayableOrder> awaitingPaymentSince(
      Instant placedBefore, Instant holdingPlacedBefore, Instant now, int limit) {
    return orders
        .findAwaitingPaymentPlacedBefore(placedBefore, holdingPlacedBefore, now, Limit.of(limit))
        .stream()
        .map(PayableOrderAccess::payable)
        .toList();
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public int deferAbandonedCheck(
      UUID orderId, Instant now, Duration baseDelay, Duration maxDelay, boolean backoff) {
    Order order =
        orders
            .findById(orderId)
            .orElseThrow(
                () -> new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order"));
    int attempts = order.deferSweepCheck(now, baseDelay, maxDelay, backoff);
    orders.saveAndFlush(order);
    return attempts;
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean cancelUnpaid(UUID orderId, String reason) {
    PayableOrder order =
        orders
            .findById(orderId)
            .map(PayableOrderAccess::payable)
            .orElseThrow(
                () -> new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order"));
    if (order.status() != OrderStatus.PENDING || !order.awaitingPayment()) {
      return false;
    }
    statuses.changeBySystem(orderId, OrderStatus.CANCELLED, reason);
    return true;
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean startPreparingPaid(UUID orderId, String reason) {
    Order order =
        orders
            .findById(orderId)
            .orElseThrow(
                () -> new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order"));
    if (order.getStatus() != OrderStatus.PENDING
        || order.getPaymentStatus() != PaymentStatus.PAID) {
      return false;
    }
    boolean waits = order.getKitchenAt().filter(clock.instant()::isBefore).isPresent();
    statuses.changeBySystem(orderId, waits ? OrderStatus.CONFIRMED : OrderStatus.PREPARING, reason);
    return true;
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean recordRefund(UUID orderId, Money amount, Map<UUID, Integer> units) {
    Order order =
        orders
            .findById(orderId)
            .orElseThrow(
                () -> new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order"));
    boolean paidBackInFull = order.recordRefund(amount, units);
    orders.saveAndFlush(order);
    events.publishEvent(new OrderRefunded(orderId, order.getLocationId()));
    return paidBackInFull;
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public Optional<RefundableOrder> recordLostDispute(UUID orderId, Money amount) {
    return orders
        .findById(orderId)
        .map(order -> {
          if (order.recordLostDispute(amount).amount().signum() > 0) {
            orders.saveAndFlush(order);
            events.publishEvent(new OrderRefunded(orderId, order.getLocationId()));
          }
          return refundableFrom(order);
        });
  }

  @Override
  @Transactional
  public Money chargeCreditCardSurcharge(UUID orderId, CardFunding funding) {
    Order order =
        orders
            .findById(orderId)
            .orElseThrow(
                () -> new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order"));
    if (order.getCreditCardSurchargeRate().isPresent()) {
      order.chargeCreditCardSurcharge(funding);
      orders.saveAndFlush(order);
    }
    return order.getTotal();
  }

  @Override
  @Transactional(readOnly = true)
  public boolean offersCreditCardSurcharge(UUID orderId) {
    return orders.findById(orderId).flatMap(Order::getCreditCardSurchargeRate).isPresent();
  }

  private static RefundableOrder refundableFrom(Order order) {
    PriceBreakdown parts = order.getBreakdown();
    Currency currency = order.getTotal().currency();
    return new RefundableOrder(
        parts.subtotal(),
        order.getFoodTax(),
        parts.discount(),
        order.getTotal(),
        order.getRefundedAmount(),
        order.getLines().stream()
            .map(line ->
                new RefundableOrder.Line(
                    line.getId(),
                    new Money(line.getUnitPrice(), currency),
                    line.getQuantity(),
                    line.getRefundedQuantity(),
                    line.getStaffDiscount()
                        .map(given -> new Money(given.amount(), currency))
                        .orElse(Money.zero(currency))))
            .toList(),
        order.getOnlineOrderingFee(),
        order
            .getCreditCardSurcharge()
            .map(CreditCardSurcharge::amount)
            .orElse(Money.zero(currency)));
  }

  private static PayableOrder payable(Order order) {
    Optional<UUID> customerId =
        order.getCustomer() instanceof OrderCustomer.SignedIn signedIn
            ? Optional.of(signedIn.userId())
            : Optional.empty();
    PaymentStatus payment = order.getPaymentStatus();
    return new PayableOrder(
        order.getId(),
        order.getLocationId(),
        order.getOrderNumber(),
        customerId,
        order.getStatus(),
        order.getPaymentMethod() == PaymentMethod.ONLINE,
        payment == PaymentStatus.PENDING || payment == PaymentStatus.FAILED,
        order.getTotal(),
        order.getFees().dishpatchFee(),
        order.getFees().estimatedProcessingFee());
  }
}
