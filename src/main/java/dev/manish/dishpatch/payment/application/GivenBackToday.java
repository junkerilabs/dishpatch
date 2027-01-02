package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.order.OrderCancelledLate;
import dev.manish.dishpatch.order.PayableOrders;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.payment.infrastructure.GiftCardEntryRepository;
import dev.manish.dishpatch.payment.infrastructure.RefundRepository;
import dev.manish.dishpatch.pricing.RefundableOrder;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.security.StaffMemberLock;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * What a manager gave guests back in the current UTC day, as refunds and as money for gift cards
 * together, so that one limit holds for both (KAN-254).
 */
@Component
class GivenBackToday {

  private final RefundRepository refunds;
  private final GiftCardEntryRepository giftCards;
  private final RefundProperties limits;
  private final StaffMemberLock staffLock;
  private final ManagedLocations managed;
  private final PayableOrders orders;
  private final Clock clock;

  /**
   * Creates the sum.
   *
   * @param refunds adds up refunds
   * @param giftCards adds up what was paid out of gift cards
   * @param limits the managers' limit
   * @param staffLock locks a manager while their total is read
   * @param managed tells a manager from an owner
   * @param orders what is left on a cancelled order
   * @param clock the current day
   */
  GivenBackToday(
      RefundRepository refunds,
      GiftCardEntryRepository giftCards,
      RefundProperties limits,
      StaffMemberLock staffLock,
      ManagedLocations managed,
      PayableOrders orders,
      Clock clock) {
    this.refunds = refunds;
    this.giftCards = giftCards;
    this.limits = limits;
    this.staffLock = staffLock;
    this.managed = managed;
    this.orders = orders;
    this.clock = clock;
  }

  /**
   * Adds up what one staff member gave back today. Failed refunds gave nothing back and do not
   * count.
   *
   * @param person who gave it back
   * @param currency only amounts in this currency, since two currencies don't add up
   * @return the total, zero when there is none
   */
  BigDecimal by(UUID person, String currency) {
    LocalDate today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    Instant from = today.atStartOfDay(ZoneOffset.UTC).toInstant();
    Instant to = today.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
    return refunds
        .sumRequestedBetween(
            person, currency, List.of(RefundStatus.PENDING, RefundStatus.SUCCEEDED), from, to)
        .add(giftCards.sumPaidOutBetween(person, currency, from, to));
  }

  /**
   * Locks a manager until the transaction ends, so that their requests count one after the other.
   * Called before the gift card is locked, as a refund onto a card locks them in that order too.
   *
   * @param staff who gives money back; an owner has no limit, so nothing is locked
   */
  void lock(StaffMember staff) {
    if (!staff.owner()) {
      staffLock.lock(staff.userId());
    }
  }

  /**
   * Refuses to cancel an order that the guest had already got when its refund would be more than
   * the manager's limit for a day. The refund then counts for that manager like any other.
   *
   * @param event the cancellation, in its own transaction
   * @throws DomainException with {@link PaymentErrorCode#REFUND_NEEDS_OWNER}
   */
  @EventListener
  void onOrderCancelledLate(OrderCancelledLate event) {
    // Owners act at every location, so they have none of their own, and no limit.
    if (managed.of(event.decidedBy()).isEmpty()) {
      return;
    }
    staffLock.lock(event.decidedBy());
    orders
        .find(event.orderId())
        .filter(order -> order.payableOnline() && !order.awaitingPayment())
        .flatMap(order -> orders.refundable(order.id()))
        .map(RefundableOrder::remaining)
        .map(left ->
            left.minus(
                new Money(
                    refunds.sumForOrder(event.orderId(), List.of(RefundStatus.PENDING)),
                    left.currency())))
        .filter(left -> left.amount().signum() > 0)
        .ifPresent(left -> requireWithinLimit(left, event.decidedBy()));
  }

  /**
   * Refuses a manager more than their limit for a day, counting this amount.
   *
   * @param amount what goes back now
   * @param staff who gives it back, locked
   * @throws DomainException with {@link PaymentErrorCode#REFUND_NEEDS_OWNER}
   */
  void requireWithinLimit(Money amount, StaffMember staff) {
    if (!staff.owner()) {
      requireWithinLimit(amount, staff.userId());
    }
  }

  private void requireWithinLimit(Money amount, UUID manager) {
    if (by(manager, amount.currency().getCurrencyCode())
            .add(amount.amount())
            .compareTo(limits.ownerApprovalAbove())
        > 0) {
      throw new DomainException(
          PaymentErrorCode.REFUND_NEEDS_OWNER,
          "Giving back more than %s in a day needs an owner."
              .formatted(limits.ownerApprovalAbove().toPlainString()));
    }
  }
}
