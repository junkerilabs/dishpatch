package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.order.TillWay;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.PaymentStatus;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.domain.RefundKind;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.payment.infrastructure.GiftCardEntryRepository;
import dev.manish.dishpatch.payment.infrastructure.PaymentRepository;
import dev.manish.dishpatch.payment.infrastructure.RefundRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;

/** Reads an order's payments at tills together with what went back on each. */
@Component
class TillLedger {

  /** An order has a handful of payments and refunds. */
  private static final Limit MOST = Limit.of(200);

  private final PaymentRepository payments;
  private final RefundRepository refunds;
  private final CustomTenders tenders;
  private final GiftCardEntryRepository giftCards;

  /**
   * Creates the reader.
   *
   * @param payments reads payments
   * @param refunds reads what went back
   * @param tenders names the locations' own ways to pay
   * @param giftCards says what payments left on gift cards
   */
  TillLedger(
      PaymentRepository payments,
      RefundRepository refunds,
      CustomTenders tenders,
      GiftCardEntryRepository giftCards) {
    this.payments = payments;
    this.refunds = refunds;
    this.tenders = tenders;
    this.giftCards = giftCards;
  }

  /**
   * An order's payments at tills.
   *
   * @param orderId the order
   * @return them, oldest first, with those that were put right
   */
  Ledger read(UUID orderId) {
    List<Payment> taken =
        payments.findByOrderIdOrderByAttemptAsc(orderId, MOST).stream()
            .filter(payment -> !payment.isOnline())
            .toList();
    if (taken.isEmpty()) {
      return new Ledger(List.of(), List.of());
    }
    List<Refund> back =
        refunds.findByOrderIdOrderByCreatedAtAscIdAsc(orderId, MOST).stream()
            .filter(refund -> refund.getStatus() != RefundStatus.FAILED)
            .toList();
    Map<UUID, String> names =
        tenders.names(
            taken.stream().map(Payment::getCustomTenderId).flatMap(Optional::stream).toList());
    return new Ledger(taken.stream().map(payment -> entry(payment, back, names)).toList(), back);
  }

  /**
   * What some payments left on the gift cards that made them, by the payment's id.
   *
   * @param entries the payments
   * @return the balances then; nothing for a payment made in another way
   */
  Map<UUID, Money> leftOnCards(List<Entry> entries) {
    Map<UUID, Payment> byCard =
        entries.stream()
            .map(Entry::payment)
            .filter(payment -> payment.getGiftCardId().isPresent())
            .collect(Collectors.toMap(Payment::getId, Function.identity()));
    return byCard.isEmpty()
        ? Map.of()
        : giftCards.findByPaymentIdIn(byCard.keySet()).stream()
            .collect(
                Collectors.toMap(
                    entry -> entry.getPaymentId().orElseThrow(),
                    entry ->
                        new Money(
                            entry.getBalanceAfter(),
                            byCard
                                .get(entry.getPaymentId().orElseThrow())
                                .getAmount()
                                .currency())));
  }

  /**
   * Refuses another payment while the guest holds their card to a reader. Call it once the order is
   * locked.
   *
   * @param orderId the order
   * @throws DomainException with {@link PaymentErrorCode#PAYMENT_IN_PROGRESS}
   */
  void requireNoneOnReader(UUID orderId) {
    if (payments.findOnReader(orderId).isPresent()) {
      throw onReader();
    }
  }

  static DomainException onReader() {
    return new DomainException(
        PaymentErrorCode.PAYMENT_IN_PROGRESS,
        "A card reader is asking the guest for their card. Finish that or cancel it first.");
  }

  private static Entry entry(Payment payment, List<Refund> back, Map<UUID, String> names) {
    return new Entry(
        payment,
        sum(payment, back, kind -> kind == RefundKind.DIFFERENCE),
        sum(payment, back, kind -> kind != RefundKind.DIFFERENCE),
        payment.getCustomTenderId().map(names::get));
  }

  private static Money sum(Payment payment, List<Refund> back, Predicate<RefundKind> kinds) {
    return back.stream()
        .filter(refund -> payment.getId().equals(refund.getPaymentId()))
        .filter(refund -> kinds.test(refund.getKind()))
        .map(Refund::getAmount)
        .reduce(Money.zero(payment.getAmount().currency()), Money::plus);
  }

  /**
   * An order's payments at tills.
   *
   * @param entries the payments, oldest first
   * @param back the refunds and differences that went back, oldest first
   */
  record Ledger(List<Entry> entries, List<Refund> back) {

    /** The payments that the order is paid with now. */
    List<Entry> counting() {
      return entries.stream().filter(Entry::counts).toList();
    }

    /** How the order is paid now, each way once. */
    List<TillWay> ways() {
      return counting().stream().map(Entry::way).distinct().toList();
    }

    /** The units per order line that guests paid for who paid for their own dishes. */
    Map<UUID, Integer> paidItems() {
      Map<UUID, Integer> units = new HashMap<>();
      counting()
          .forEach(entry ->
              entry
                  .payment()
                  .getPaidItems()
                  .forEach((line, count) -> units.merge(line, count, Integer::sum)));
      return units;
    }

    Optional<Entry> find(UUID paymentId) {
      return entries.stream()
          .filter(entry -> entry.payment().getId().equals(paymentId))
          .findFirst();
    }

    /** The number of the next payment, counting those that were put right. */
    int nextAttempt() {
      return entries.stream().mapToInt(entry -> entry.payment().getAttempt()).max().orElse(0) + 1;
    }
  }

  /**
   * A payment at a till.
   *
   * @param payment the payment
   * @param returned the differences that went back on it
   * @param refunded the refunds that went back on it, or are about to
   * @param tenderName what the location's own way to pay is called
   */
  record Entry(Payment payment, Money returned, Money refunded, Optional<String> tenderName) {

    /**
     * Whether the order is paid with it, all or part: it was not put right nor given back whole.
     */
    boolean counts() {
      return payment.getStatus() == PaymentStatus.SUCCEEDED
          && payment.getAmount().isGreaterThan(returned);
    }

    /** What could still go back on it. */
    Money left() {
      return payment.getStatus() == PaymentStatus.SUCCEEDED
          ? payment.getAmount().minus(returned).minus(refunded)
          : Money.zero(payment.getAmount().currency());
    }

    TillWay way() {
      return new TillWay(
          CashPayments.type(payment.getProvider()),
          payment.getCustomTenderId().orElse(null),
          tenderName.orElse(null));
    }
  }
}
