package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.RefundStatus;
import dev.manish.dishpatch.payment.infrastructure.GiftCardEntryRepository;
import dev.manish.dishpatch.payment.infrastructure.RefundRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.security.StaffMemberLock;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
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
  private final Clock clock;

  /**
   * Creates the sum.
   *
   * @param refunds adds up refunds
   * @param giftCards adds up what was paid out of gift cards
   * @param limits the managers' limit
   * @param staffLock locks a manager while their total is read
   * @param clock the current day
   */
  GivenBackToday(
      RefundRepository refunds,
      GiftCardEntryRepository giftCards,
      RefundProperties limits,
      StaffMemberLock staffLock,
      Clock clock) {
    this.refunds = refunds;
    this.giftCards = giftCards;
    this.limits = limits;
    this.staffLock = staffLock;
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
   * Refuses a manager more than their limit for a day, counting this amount.
   *
   * @param amount what goes back now
   * @param staff who gives it back, locked
   * @throws DomainException with {@link PaymentErrorCode#REFUND_NEEDS_OWNER}
   */
  void requireWithinLimit(Money amount, StaffMember staff) {
    if (!staff.owner()
        && by(staff.userId(), amount.currency().getCurrencyCode())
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
