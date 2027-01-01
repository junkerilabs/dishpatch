package dev.manish.dishpatch.payment.application;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.manish.dishpatch.order.OrderErrorCode;
import dev.manish.dishpatch.order.OrderTender;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.order.TillOrder;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.application.TillLedger.Entry;
import dev.manish.dishpatch.payment.application.TillLedger.Ledger;
import dev.manish.dishpatch.payment.domain.CustomTender;
import dev.manish.dishpatch.payment.domain.DrawerSession;
import dev.manish.dishpatch.payment.domain.GiftCard;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentProvider;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository.TakenAt;
import dev.manish.dishpatch.pricing.RefundableOrder;
import dev.manish.dishpatch.pricing.SplitPricing;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.idempotency.IdempotentOperation;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequests;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Takes an order's total at a till in parts, and puts payments right afterwards. Guests pay half in
 * cash and half by card, each their own dishes or an even share; the order stays one order and is
 * paid once the parts come to its total. A payment may get a tip, have some of it go back after
 * staff changed the order, or be changed to the way the guest really paid.
 *
 * <p>Whoever moves money for an order locks the drawer first, then the order, and only then reads
 * what was paid, so two tills that act on one order take turns. Each request says what it expects
 * to be left to pay, so the second of them is told instead of taking a part nobody owes.
 */
@Service
public class TillPayments {

  private final DrawerSessions drawers;
  private final PayableOrders orders;
  private final PaymentRepository payments;
  private final TillLedger ledgers;
  private final CustomTenders tenders;
  private final SplitPricing pricing;
  private final GiftCardBalances giftCards;
  private final RefundRequests refundRequests;
  private final IdempotentRequests idempotentRequests;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param drawers finds the till's drawer
   * @param orders reads orders and records their payments
   * @param payments saves payments
   * @param ledgers reads what was paid and went back
   * @param tenders finds the location's own ways to pay
   * @param pricing works out what some dishes come to
   * @param giftCards locks gift cards and moves their balances
   * @param refundRequests records what goes back, with the managers' limit
   * @param idempotentRequests answers retried requests
   * @param events publishes audit events
   */
  @SuppressWarnings("checkstyle:ParameterNumber") // each collaborator is a separate concern
  TillPayments(
      DrawerSessions drawers,
      PayableOrders orders,
      PaymentRepository payments,
      TillLedger ledgers,
      CustomTenders tenders,
      SplitPricing pricing,
      GiftCardBalances giftCards,
      RefundRequests refundRequests,
      IdempotentRequests idempotentRequests,
      ApplicationEventPublisher events) {
    this.drawers = drawers;
    this.orders = orders;
    this.payments = payments;
    this.ledgers = ledgers;
    this.tenders = tenders;
    this.pricing = pricing;
    this.giftCards = giftCards;
    this.refundRequests = refundRequests;
    this.idempotentRequests = idempotentRequests;
    this.events = events;
  }

  /**
   * What some of an order's dishes come to, for a guest who pays for their own.
   *
   * @param orderId the order
   * @param items the units per order line
   * @param staff who asks
   * @return their share of the total, no more than is left to pay
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     PaymentErrorCode#ORDER_ALREADY_PAID}, {@link PaymentErrorCode#CARD_NOT_TAKEN} or {@link
   *     PaymentErrorCode#PART_PAYMENT_INVALID}
   */
  @Transactional
  public Share quote(UUID orderId, Map<UUID, Integer> items, StaffMember staff) {
    TillOrder order = payable(orderId, staff);
    Money share = share(order, ledgers.read(orderId), items);
    return new Share(
        share.amount(), order.due().amount(), order.due().currency().getCurrencyCode());
  }

  /**
   * Takes a part of an order's total, or all that is left. A retry with the same idempotency key
   * gets the first answer back.
   *
   * @param orderId the order
   * @param ask what is paid and how
   * @param staff who takes it, at a till
   * @param idempotencyKey the client's key for this request
   * @return the payment and what is left, as first answered
   * @throws DomainException with {@link PaymentErrorCode#DRAWER_NOT_OPEN}, {@link
   *     PaymentErrorCode#ORDER_DUE_CHANGED}, {@link PaymentErrorCode#CASH_TOO_LITTLE}, {@link
   *     PaymentErrorCode#CUSTOM_TENDER_NOT_OFFERED} or as {@link #quote} does
   */
  @Transactional
  public IdempotentResponse<TillPayment> take(
      UUID orderId, Ask ask, StaffMember staff, String idempotencyKey) {
    IdempotentRequest request =
        IdempotentRequest.of(
            IdempotentOperation.CREATE_PAYMENT,
            staff.userId().toString(),
            idempotencyKey,
            new PartRequest(orderId, ask));
    return idempotentRequests.run(
        request, HttpStatus.CREATED, TillPayment.class, () -> record(orderId, ask, staff));
  }

  private TillPayment record(UUID orderId, Ask ask, StaffMember staff) {
    if (ask.way().provider().isDeliveryService()) {
      throw new DomainException(
          PaymentErrorCode.PART_PAYMENT_INVALID,
          "A delivery service is paid for a whole order, not for a part of it.");
    }
    final Optional<DrawerSession> drawer =
        ask.way() == Way.CASH ? Optional.of(drawers.lockOpen(staff)) : Optional.empty();
    TillOrder order = payable(orderId, staff);
    ledgers.requireNoneOnReader(orderId);
    requireDue(order, ask.due());
    Ledger ledger = ledgers.read(orderId);
    Money part = part(order, ledger, ask.amount(), ask.items());
    if (ask.way() == Way.GIFT_CARD) {
      return payWithGiftCard(order, ledger, ask, part, staff);
    }
    Money tip = money(ask.tip(), part);
    Payment payment =
        newPayment(order, ask.way(), ask.tenderId(), part, ask.given(), ask.reference(), staff)
            .apply(drawer.orElse(null))
            .asPart(ledger.nextAttempt(), ask.items());
    if (tip.amount().signum() > 0) {
      payment.changeTip(tip);
    }
    Payment saved = payments.saveAndFlush(payment);
    TillOrder after =
        orders.recordTillPayment(orderId, saved.getAmount(), tip, ledgers.read(orderId).ways());
    drawer.ifPresent(drawers::used);
    return view(saved, after);
  }

  /** Takes the part off a gift card, or all that is left on the card when that is less. */
  private TillPayment payWithGiftCard(
      TillOrder order, Ledger ledger, Ask ask, Money asked, StaffMember staff) {
    GiftCard card =
        giftCards.lockToPay(Objects.requireNonNull(ask.code(), "code"), asked.currency());
    final boolean all = !asked.isGreaterThan(card.getBalance());
    Payment payment =
        payments.saveAndFlush(
            Payment.giftCard(
                    order.id(),
                    order.locationId(),
                    card,
                    all ? asked : card.getBalance(),
                    staff.userId(),
                    staff.till().orElseThrow())
                // Dishes that the card pays only in part are not paid yet.
                .asPart(ledger.nextAttempt(), all ? ask.items() : Map.of()));
    giftCards.spend(card, payment);
    TillOrder after =
        orders.recordTillPayment(
            order.id(),
            payment.getAmount(),
            Money.zero(asked.currency()),
            ledgers.read(order.id()).ways());
    return view(payment, after, card.getBalance());
  }

  /**
   * What a guest is about to pay with a card on a reader (KAN-374). The order stays locked until
   * the caller's transaction ends.
   *
   * @param orderId the order
   * @param amount how much of it, or {@code null} for all that is left or for {@code items}
   * @param items the units per order line that the guest pays for; empty for an amount
   * @param due what the till showed as left to pay, or {@code null} not to check it
   * @param staff who takes it, at a till
   * @return the amount, and the number of the payment
   * @throws DomainException with {@link PaymentErrorCode#PAYMENT_IN_PROGRESS} or as {@link #take}
   *     does
   */
  @Transactional
  Owed owed(
      UUID orderId,
      @Nullable BigDecimal amount,
      Map<UUID, Integer> items,
      @Nullable BigDecimal due,
      StaffMember staff) {
    TillOrder order = payable(orderId, staff);
    ledgers.requireNoneOnReader(orderId);
    requireDue(order, due);
    Ledger ledger = ledgers.read(orderId);
    return new Owed(order.locationId(), part(order, ledger, amount, items), ledger.nextAttempt());
  }

  /** The order is as the till showed it when staff pressed pay. */
  private static void requireDue(TillOrder order, @Nullable BigDecimal shown) {
    if (shown != null && order.due().amount().compareTo(shown) != 0) {
      throw new DomainException(
          PaymentErrorCode.ORDER_DUE_CHANGED,
          "%s is left to pay now. Look at the order again before you take more."
              .formatted(order.due().amount().toPlainString()));
    }
  }

  /** What the guest pays of the order, without a tip. */
  private Money part(
      TillOrder order, Ledger ledger, @Nullable BigDecimal asked, Map<UUID, Integer> items) {
    if (!items.isEmpty()) {
      return share(order, ledger, items);
    }
    if (asked == null) {
      return order.due();
    }
    Money part = money(asked, order.due());
    if (part.isGreaterThan(order.due())) {
      throw new DomainException(
          PaymentErrorCode.PART_PAYMENT_INVALID,
          "Only %s is left to pay.".formatted(order.due().amount().toPlainString()));
    }
    return part;
  }

  private Money share(TillOrder order, Ledger ledger, Map<UUID, Integer> items) {
    RefundableOrder amounts = orders.refundable(order.id()).orElseThrow();
    Map<UUID, Integer> units = new HashMap<>();
    amounts.lines().forEach(line -> units.put(line.lineId(), line.quantity()));
    Map<UUID, Integer> paid = new HashMap<>();
    // A dish that staff took off since counts no more, and neither do units of it.
    ledger
        .paidItems()
        .forEach((line, count) -> paid.put(line, Math.min(count, units.getOrDefault(line, 0))));
    items.forEach((line, count) -> {
      if (count > units.getOrDefault(line, 0) - paid.getOrDefault(line, 0)) {
        throw new DomainException(
            PaymentErrorCode.PART_PAYMENT_INVALID,
            "A dish you picked is paid already, or no longer on the order.");
      }
    });
    boolean lastOnes =
        units.entrySet().stream()
            .allMatch(line ->
                line.getValue()
                    <= paid.getOrDefault(line.getKey(), 0) + items.getOrDefault(line.getKey(), 0));
    if (lastOnes) {
      return order.due();
    }
    Money tips =
        ledger.counting().stream()
            .map(entry -> entry.payment().getTip())
            .reduce(Money.zero(order.total().currency()), Money::plus);
    Money share = pricing.share(amounts, order.total().minus(tips), paid, items);
    if (share.amount().signum() == 0) {
      throw new DomainException(
          PaymentErrorCode.PART_PAYMENT_INVALID, "These dishes cost nothing. Pick others too.");
    }
    return share.isGreaterThan(order.due()) ? order.due() : share;
  }

  /**
   * Sets the tip that a guest left on the card machine, when staff record it after the card.
   *
   * @param orderId the order
   * @param paymentId the payment on the card machine
   * @param tip the whole tip; zero for none
   * @param staff who records it, at a till
   * @return the payment with it
   * @throws DomainException with {@link OrderErrorCode#ORDER_NOT_FOUND}, {@link
   *     PlatformErrorCode#NOT_FOUND} or {@link PaymentErrorCode#TILL_PAYMENT_NOT_CHANGEABLE}
   */
  @Transactional
  public TillPayment tip(UUID orderId, UUID paymentId, BigDecimal tip, StaffMember staff) {
    TillOrder order = lock(orderId, staff);
    Payment payment = changeable(order, ledgers.read(orderId), paymentId).payment();
    if (payment.getProvider() != PaymentProvider.CARD_MACHINE) {
      throw notChangeable("Only a payment on the card machine takes a tip.");
    }
    Money before = payment.getTip();
    Money more = payment.changeTip(money(tip, before));
    if (more.amount().signum() == 0) {
      return view(payment, order);
    }
    Payment saved = payments.saveAndFlush(payment);
    TillOrder after = orders.recordTillCorrection(orderId, more, ledgers.read(orderId).ways());
    audit(
        "CARD_TIP_CHANGED",
        saved,
        staff,
        "%s to %s"
            .formatted(before.amount().toPlainString(), saved.getTip().amount().toPlainString()));
    return view(saved, after);
  }

  /**
   * Gives back what a guest paid more than the order comes to since staff changed it, or a part of
   * the order that they pay another way after all. Managers and owners do, up to the same limit as
   * for a refund.
   *
   * @param orderId the order
   * @param paymentId the payment that it goes back on
   * @param amount how much, or {@code null} for all that goes back on this payment
   * @param reason why, kept with it
   * @param staff the manager or owner, at a till
   * @param idempotencyKey the client's key for this request
   * @return what went back, as first answered
   * @throws DomainException with {@link PaymentErrorCode#DRAWER_NOT_OPEN}, {@link
   *     OrderErrorCode#ORDER_NOT_FOUND}, {@link PlatformErrorCode#NOT_FOUND}, {@link
   *     PaymentErrorCode#TILL_PAYMENT_NOT_CHANGEABLE}, {@link
   *     PaymentErrorCode#TILL_RETURN_TOO_MUCH} or {@link PaymentErrorCode#REFUND_NEEDS_OWNER}
   */
  @Transactional
  public IdempotentResponse<RefundView> giveBack(
      UUID orderId,
      UUID paymentId,
      @Nullable BigDecimal amount,
      String reason,
      StaffMember staff,
      String idempotencyKey) {
    IdempotentRequest request =
        IdempotentRequest.of(
            IdempotentOperation.REFUND_ORDER,
            staff.userId().toString(),
            idempotencyKey,
            new ReturnRequest(orderId, paymentId, amount, reason));
    return idempotentRequests.run(
        request,
        HttpStatus.CREATED,
        RefundView.class,
        () -> RefundView.of(recordReturn(orderId, paymentId, amount, reason, staff)));
  }

  private Refund recordReturn(
      UUID orderId, UUID paymentId, @Nullable BigDecimal asked, String reason, StaffMember staff) {
    final Optional<DrawerSession> drawer =
        takenAt(paymentId, orderId).provider() == PaymentProvider.CASH
            ? Optional.of(drawers.lockOpen(staff))
            : Optional.empty();
    TillOrder order = lock(orderId, staff);
    Entry entry = changeable(order, ledgers.read(orderId), paymentId);
    Payment payment = entry.payment();
    if (payment.getProvider().isDeliveryService()) {
      throw notChangeable("The delivery service gives its guest the money back.");
    }
    final Money withoutTip = entry.left().minus(payment.getTip());
    Money most = withoutTip;
    if (order.paid()) {
      // Staff changed the order since, and the guest paid more than it comes to.
      most = withoutTip.isGreaterThan(order.giveBack()) ? order.giveBack() : withoutTip;
    }
    // A part that the guest pays another way goes back whole with its tip, or some of it without.
    final boolean whole =
        !order.paid() && (asked == null || asked.compareTo(entry.left().amount()) == 0);
    final Money tipBack = whole ? payment.getTip() : Money.zero(most.currency());
    Money back = asked == null ? most : money(asked, most);
    if (whole) {
      back = entry.left();
    } else if (!order.paid() && back.equals(withoutTip)) {
      throw new DomainException(
          PaymentErrorCode.TILL_RETURN_TOO_MUCH, "Give the tip back with the whole payment.");
    }
    if (back.amount().signum() <= 0 || back.minus(tipBack).isGreaterThan(most)) {
      throw new DomainException(
          PaymentErrorCode.TILL_RETURN_TOO_MUCH,
          most.amount().signum() == 0
              ? "Nothing goes back on this order. Refund it instead."
              : "At most %s goes back on this payment.".formatted(most.amount().toPlainString()));
    }
    final Refund refund =
        refundRequests.recordDifference(payment, back, reason, staff, drawer.orElse(null));
    giftCards.putBack(payment, refund, staff);
    if (tipBack.amount().signum() > 0) {
      payment.tipWentBack();
      payments.saveAndFlush(payment);
    }
    orders.recordTillReturn(orderId, back, tipBack, ledgers.read(orderId).ways());
    drawer.ifPresent(drawers::used);
    return refund;
  }

  /**
   * Changes the way to pay of a payment that staff recorded wrong, such as cash typed as card. No
   * money moves: this only says what really happened. The payment as it was stays, marked as put
   * right. Cash counts in the drawer that the till had open then, and a drawer that was counted
   * since keeps its count. A tip goes away with the card machine.
   *
   * @param orderId the order
   * @param paymentId the payment
   * @param ask how the guest really paid
   * @param staff the manager or owner, at a till
   * @param idempotencyKey the client's key for this request
   * @return the payment that takes its place, as first answered
   * @throws DomainException with {@link PaymentErrorCode#DRAWER_NOT_OPEN}, {@link
   *     OrderErrorCode#ORDER_NOT_FOUND}, {@link PlatformErrorCode#NOT_FOUND}, {@link
   *     PaymentErrorCode#CUSTOM_TENDER_NOT_OFFERED} or {@link
   *     PaymentErrorCode#TILL_PAYMENT_NOT_CHANGEABLE}
   */
  @Transactional
  public IdempotentResponse<TillPayment> correct(
      UUID orderId, UUID paymentId, Correction ask, StaffMember staff, String idempotencyKey) {
    IdempotentRequest request =
        IdempotentRequest.of(
            IdempotentOperation.CREATE_PAYMENT,
            staff.userId().toString(),
            idempotencyKey,
            new CorrectionRequest(orderId, paymentId, ask));
    return idempotentRequests.run(
        request,
        HttpStatus.CREATED,
        TillPayment.class,
        () -> recordCorrection(orderId, paymentId, ask, staff));
  }

  private TillPayment recordCorrection(
      UUID orderId, UUID paymentId, Correction ask, StaffMember staff) {
    TakenAt taken = takenAt(paymentId, orderId);
    // The drawer that the cash is in, or never was in: counting it takes turns with this.
    Optional<DrawerSession> then =
        ask.way() == Way.CASH || taken.provider() == PaymentProvider.CASH
            ? drawers.lockAt(taken.deviceId(), taken.createdAt())
            : Optional.empty();
    final DrawerSession drawer =
        ask.way() == Way.CASH ? then.orElseGet(() -> drawers.lockOpen(staff)) : null;
    TillOrder order = lock(orderId, staff);
    Ledger ledger = ledgers.read(orderId);
    Entry entry = changeable(order, ledger, paymentId);
    Payment wrong = entry.payment();
    if (wrong.getProvider() == PaymentProvider.GIFT_CARD) {
      throw notChangeable("Give the money back on the gift card, then take it the other way.");
    }
    if (wrong.isOnReader()) {
      throw notChangeable("Stripe charged this card. Refund it instead.");
    }
    if (entry.returned().amount().signum() > 0) {
      throw notChangeable("Some of this payment went back already.");
    }
    if (wrong.getProvider() == ask.way().provider()
        && wrong.getCustomTenderId().equals(Optional.ofNullable(ask.tenderId()))) {
      throw notChangeable("The payment is recorded that way already.");
    }
    if (ask.way().provider().isDeliveryService()
        && (ledger.counting().size() > 1 || !order.held().equals(order.total()))) {
      throw notChangeable("A delivery service is paid for a whole order, not for a part of it.");
    }
    Money tipDropped = wrong.getTip();
    wrong.replaced();
    payments.saveAndFlush(wrong);
    Payment right =
        payments.saveAndFlush(
            newPayment(
                    order,
                    ask.way(),
                    ask.tenderId(),
                    wrong.getAmount().minus(tipDropped),
                    null,
                    ask.reference(),
                    new Taker(wrong.getTakenBy().orElseThrow(), wrong.getDeviceId().orElseThrow()))
                .apply(drawer)
                .asPart(ledger.nextAttempt(), wrong.getPaidItems())
                .correcting(wrong, staff.userId()));
    TillOrder after =
        orders.recordTillCorrection(
            orderId,
            new Money(tipDropped.amount().negate(), tipDropped.currency()),
            ledgers.read(orderId).ways());
    audit(
        "PAYMENT_CORRECTED",
        right,
        staff,
        "%s, was %s on payment %s"
            .formatted(right.getProvider(), wrong.getProvider(), wrong.getId()));
    return view(right, after);
  }

  private TakenAt takenAt(UUID paymentId, UUID orderId) {
    return payments.findTakenAt(paymentId, orderId).orElseThrow(TillPayments::noSuchPayment);
  }

  private TillOrder lock(UUID orderId, StaffMember staff) {
    return orders
        .lockForTill(orderId)
        .filter(order -> staff.worksAt(order.locationId()))
        .orElseThrow(() -> new DomainException(OrderErrorCode.ORDER_NOT_FOUND, "No such order."));
  }

  private TillOrder payable(UUID orderId, StaffMember staff) {
    TillOrder order = lock(orderId, staff);
    if (order.paid()) {
      throw new DomainException(
          PaymentErrorCode.ORDER_ALREADY_PAID, "This order was paid already.");
    }
    if (!order.payable()) {
      throw new DomainException(
          PaymentErrorCode.CARD_NOT_TAKEN,
          "A till takes payment only for an order to be paid at the restaurant, and not once it was"
              + " cancelled.");
    }
    return order;
  }

  /** A payment that still counts, of an order that was neither cancelled nor refunded. */
  private static Entry changeable(TillOrder order, Ledger ledger, UUID paymentId) {
    Entry entry = ledger.find(paymentId).orElseThrow(TillPayments::noSuchPayment);
    if (!order.adjustable()) {
      throw notChangeable("The order was cancelled, or some of it was refunded.");
    }
    if (!entry.counts()) {
      throw notChangeable("This payment was put right or given back already.");
    }
    return entry;
  }

  /** The payment to save, once its drawer is known. */
  private Function<DrawerSession, Payment> newPayment(
      TillOrder order,
      Way way,
      @Nullable UUID tenderId,
      Money amount,
      @Nullable BigDecimal given,
      @Nullable String reference,
      StaffMember staff) {
    return newPayment(
        order,
        way,
        tenderId,
        amount,
        given,
        reference,
        new Taker(staff.userId(), staff.till().orElseThrow()));
  }

  private Function<DrawerSession, Payment> newPayment(
      TillOrder order,
      Way way,
      @Nullable UUID tenderId,
      Money amount,
      @Nullable BigDecimal given,
      @Nullable String reference,
      Taker taker) {
    if (way == Way.CASH) {
      Money cash = given == null ? amount : money(given, amount);
      if (amount.isGreaterThan(cash)) {
        throw new DomainException(
            PaymentErrorCode.CASH_TOO_LITTLE,
            "This part comes to %s, which is more than the guest gave."
                .formatted(amount.amount().toPlainString()));
      }
      return drawer -> Payment.cash(order.id(), amount, cash, taker.person(), drawer);
    }
    if (way == Way.CUSTOM_TENDER) {
      CustomTender tender = tenders.offered(tenderId, order.locationId());
      return drawer ->
          Payment.customTender(
              order.id(),
              order.locationId(),
              tender,
              amount,
              reference,
              taker.person(),
              taker.device());
    }
    return drawer ->
        Payment.outsideDrawer(
            order.id(),
            order.locationId(),
            way.provider(),
            amount,
            reference,
            taker.person(),
            taker.device());
  }

  private void audit(String action, Payment payment, StaffMember staff, String detail) {
    events.publishEvent(
        new AuditEvent(
                action,
                AuditEvent.Outcome.SUCCESS,
                staff.userId(),
                "payment",
                payment.getId().toString())
            .withDetail(detail));
  }

  private static Money money(@Nullable BigDecimal amount, Money like) {
    return amount == null
        ? Money.zero(like.currency())
        : new Money(amount.setScale(like.currency().getDefaultFractionDigits()), like.currency());
  }

  private static DomainException noSuchPayment() {
    return new DomainException(PlatformErrorCode.NOT_FOUND, "No such payment of this order.");
  }

  private static DomainException notChangeable(String why) {
    return new DomainException(PaymentErrorCode.TILL_PAYMENT_NOT_CHANGEABLE, why);
  }

  private static TillPayment view(Payment payment, TillOrder after) {
    return view(payment, after, null);
  }

  private static TillPayment view(Payment payment, TillOrder after, @Nullable Money cardLeft) {
    return new TillPayment(
        payment.getId(),
        payment.getOrderId(),
        CashPayments.type(payment.getProvider()),
        payment.getAmount().amount(),
        payment.getTip().amount(),
        payment.getCashGiven().map(Money::amount).orElse(null),
        payment.getCashGiven().map(given -> given.minus(payment.getAmount()).amount()).orElse(null),
        payment.getAmount().currency().getCurrencyCode(),
        payment.getReference().orElse(null),
        payment.getDrawerSessionId().orElse(null),
        payment.getCreatedAt(),
        after.total().amount(),
        after.due().amount(),
        cardLeft == null ? null : cardLeft.amount());
  }

  /** The ways to pay that staff pick from, when they take a part or put a payment right. */
  public enum Way {
    /** Cash, in the till's drawer. */
    CASH(PaymentProvider.CASH),
    /** A card, on the restaurant's own card machine. */
    CARD(PaymentProvider.CARD_MACHINE),
    /** One of the location's own ways to pay. */
    CUSTOM_TENDER(PaymentProvider.CUSTOM_TENDER),
    /** One of the restaurant's own gift cards. */
    GIFT_CARD(PaymentProvider.GIFT_CARD),
    /** Grubhub, for a whole order. */
    GRUBHUB(PaymentProvider.GRUBHUB),
    /** DoorDash, for a whole order. */
    DOORDASH(PaymentProvider.DOORDASH),
    /** Uber Eats, for a whole order. */
    UBER_EATS(PaymentProvider.UBER_EATS);

    private final PaymentProvider provider;

    Way(PaymentProvider provider) {
      this.provider = provider;
    }

    PaymentProvider provider() {
      return provider;
    }
  }

  /**
   * A part of an order to take.
   *
   * @param way cash, a card or one of the location's own ways to pay
   * @param tenderId which of the location's own ways to pay, or {@code null}
   * @param amount how much of the order it pays, without the tip; {@code null} for all that is left
   *     or for {@code items}
   * @param items the units per order line that the guest pays for; empty for an amount
   * @param due what the till showed as left to pay, or {@code null} not to check it
   * @param given the cash that the guest handed over, or {@code null} for just enough
   * @param reference the slip's number or such as a voucher's, or {@code null}
   * @param tip the tip on top of the amount, or {@code null} for none
   * @param code the gift card's code, or {@code null}; a card with less on it pays what it has
   */
  public record Ask(
      Way way,
      @Nullable UUID tenderId,
      @Nullable BigDecimal amount,
      Map<UUID, Integer> items,
      @Nullable BigDecimal due,
      @Nullable BigDecimal given,
      @Nullable String reference,
      @Nullable BigDecimal tip,
      @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable String code) {

    /** Copies the items. */
    public Ask {
      Objects.requireNonNull(way, "way");
      items = Map.copyOf(items);
    }
  }

  /**
   * How a guest really paid.
   *
   * @param way how
   * @param tenderId which of the location's own ways to pay, or {@code null}
   * @param reference the slip's number, the service's order number or such as a voucher's, or
   *     {@code null}
   */
  public record Correction(Way way, @Nullable UUID tenderId, @Nullable String reference) {}

  /**
   * What some dishes come to.
   *
   * @param amount their share of the order's total
   * @param due what is left to pay of the order, them included
   * @param currency the amounts' currency
   */
  public record Share(BigDecimal amount, BigDecimal due, String currency) {}

  /**
   * A payment of an order, or of a part of it.
   *
   * @param id the payment
   * @param orderId the order
   * @param type what it was made with
   * @param amount what the guest paid, with the tip
   * @param tip the tip in it
   * @param given the cash that the guest handed over; absent for any other way
   * @param change what goes back out of that; absent for any other way
   * @param currency the amounts' currency
   * @param reference the slip's number or such as a voucher's; absent for none
   * @param drawerSessionId the drawer session that the cash belongs to; absent for any other way
   * @param takenAt when
   * @param total what the order comes to now
   * @param due what is still to be paid of it
   * @param giftCardLeft what is left on the gift card that paid; absent for any other way
   */
  public record TillPayment(
      UUID id,
      UUID orderId,
      OrderTender.Type type,
      BigDecimal amount,
      BigDecimal tip,
      @Nullable BigDecimal given,
      @Nullable BigDecimal change,
      String currency,
      @Nullable String reference,
      @Nullable UUID drawerSessionId,
      Instant takenAt,
      BigDecimal total,
      BigDecimal due,
      @Nullable BigDecimal giftCardLeft) {}

  /**
   * What a guest is about to pay.
   *
   * @param locationId the order's location
   * @param amount how much
   * @param attempt the number of the payment on the order
   */
  record Owed(UUID locationId, Money amount, int attempt) {}

  /** Who took a payment, and on which till. */
  private record Taker(UUID person, UUID device) {}

  /** What the idempotency key of a part covers, told from a whole payment with the same key. */
  private record PartRequest(UUID orderId, Ask part) {}

  /** What the idempotency key of money that goes back covers. */
  private record ReturnRequest(
      UUID orderId, UUID paymentId, @Nullable BigDecimal amount, String reason) {}

  /** What the idempotency key of a correction covers. */
  private record CorrectionRequest(UUID orderId, UUID paymentId, Correction correction) {}
}
