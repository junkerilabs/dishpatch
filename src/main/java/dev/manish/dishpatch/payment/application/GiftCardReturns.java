package dev.manish.dishpatch.payment.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.payment.GiftCardBought;
import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.GiftCard;
import dev.manish.dishpatch.payment.domain.GiftCardEntry;
import dev.manish.dishpatch.payment.domain.GiftCardEntryKind;
import dev.manish.dishpatch.payment.domain.GiftCardPurchase;
import dev.manish.dishpatch.payment.infrastructure.GiftCardEntryRepository;
import dev.manish.dishpatch.payment.infrastructure.GiftCardPurchaseRepository;
import dev.manish.dishpatch.payment.infrastructure.GiftCardRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.jobs.RequestIdTaskData;
import dev.manish.dishpatch.shared.jobs.TenantTaskData;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * What managers do with a card that a guest bought on the website (KAN-500): send its code again,
 * or give what is left on it back to the card that paid for it.
 */
@Service
public class GiftCardReturns {

  private final GiftCardPurchaseRepository purchases;
  private final GiftCardRepository cards;
  private final GiftCardEntryRepository entries;
  private final GiftCardBalances balances;
  private final RefundProperties limits;
  private final SchedulerClient scheduler;
  private final Clock clock;
  private final ApplicationEventPublisher events;

  /**
   * Creates the service.
   *
   * @param purchases finds what guests bought
   * @param cards saves the cards
   * @param entries records what came off them
   * @param balances locks a card
   * @param limits above how much an owner has to
   * @param scheduler sends it in the background, until Stripe has it
   * @param clock the time source
   * @param events publishes audit events, and the emails to send
   */
  @SuppressWarnings({"checkstyle:ParameterNumber", "java:S107"}) // each is a separate concern
  GiftCardReturns(
      GiftCardPurchaseRepository purchases,
      GiftCardRepository cards,
      GiftCardEntryRepository entries,
      GiftCardBalances balances,
      RefundProperties limits,
      SchedulerClient scheduler,
      Clock clock,
      ApplicationEventPublisher events) {
    this.purchases = purchases;
    this.cards = cards;
    this.entries = entries;
    this.balances = balances;
    this.limits = limits;
    this.scheduler = scheduler;
    this.clock = clock;
    this.events = events;
  }

  /**
   * Gives what is left on a card back to the buyer, at most what they paid.
   *
   * @param cardId the card
   * @param staff the manager or owner
   * @return how much goes back
   * @throws DomainException with {@link PaymentErrorCode#GIFT_CARD_NOT_FOUND}, {@link
   *     PaymentErrorCode#GIFT_CARD_NOT_BOUGHT_ONLINE}, {@link PaymentErrorCode#GIFT_CARD_EMPTY},
   *     {@link PaymentErrorCode#GIFT_CARD_BLOCKED} or {@link PaymentErrorCode#REFUND_NEEDS_OWNER}
   */
  @Transactional
  public Money refund(UUID cardId, StaffMember staff) {
    GiftCard card = balances.lock(cardId);
    GiftCardPurchase purchase =
        purchases.findLockedByGiftCardId(cardId).orElseThrow(GiftCardReturns::soldAtTill);
    Money left = card.getBalance();
    Money most = purchase.getRefundable();
    final Money back = left.isGreaterThan(most) ? most : left;
    if (back.amount().signum() == 0) {
      throw new DomainException(
          PaymentErrorCode.GIFT_CARD_EMPTY, "Nothing is left on this gift card to give back.");
    }
    if (!staff.owner() && back.amount().compareTo(limits.ownerApprovalAbove()) > 0) {
      throw new DomainException(
          PaymentErrorCode.REFUND_NEEDS_OWNER,
          "Giving back more than %s needs an owner."
              .formatted(limits.ownerApprovalAbove().toPlainString()));
    }
    card.take(back);
    cards.saveAndFlush(card);
    GiftCardEntry entry =
        entries.saveAndFlush(
            GiftCardEntry.online(
                card,
                GiftCardEntryKind.PAID_OUT,
                back,
                GiftCardBalances.where(purchase.getLocationId(), staff)));
    purchase.refund(back);
    purchases.saveAndFlush(purchase);
    Instant now = clock.instant();
    scheduler.scheduleIfNotExists(
        GiftCardRefundTask.TASK
            .instance(entry.getId().toString())
            .data(
                new GiftCardRefundTask(
                    entry.getId(),
                    purchase.getId(),
                    back.amount(),
                    now,
                    TenantTaskData.currentTenantId(),
                    RequestIdTaskData.currentRequestId()))
            .scheduledTo(now));
    audit("GIFT_CARD_REFUNDED", card, staff);
    return back;
  }

  /**
   * Sends a card's code again, to the address that the buyer gave.
   *
   * @param cardId the card
   * @param staff the manager or owner
   * @throws DomainException with {@link PaymentErrorCode#GIFT_CARD_NOT_FOUND}, {@link
   *     PaymentErrorCode#GIFT_CARD_NOT_BOUGHT_ONLINE} or {@link PaymentErrorCode#GIFT_CARD_BLOCKED}
   */
  @Transactional
  public void emailAgain(UUID cardId, StaffMember staff) {
    GiftCard card = balances.lock(cardId);
    GiftCardPurchase purchase =
        purchases.findByGiftCardId(cardId).orElseThrow(GiftCardReturns::soldAtTill);
    events.publishEvent(new GiftCardBought(purchase.getId(), UUID.randomUUID(), false));
    audit("GIFT_CARD_EMAILED_AGAIN", card, staff);
  }

  private static DomainException soldAtTill() {
    return new DomainException(
        PaymentErrorCode.GIFT_CARD_NOT_BOUGHT_ONLINE,
        "This card was not bought on the website. Give the money back at a till.");
  }

  private void audit(String action, GiftCard card, StaffMember staff) {
    events.publishEvent(
        new AuditEvent(
            action,
            AuditEvent.Outcome.SUCCESS,
            staff.operator() ? null : staff.userId(),
            "gift_card",
            card.getId().toString()));
  }
}
