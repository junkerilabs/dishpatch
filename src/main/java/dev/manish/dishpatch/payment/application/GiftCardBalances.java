package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.payment.PaymentErrorCode;
import dev.manish.dishpatch.payment.domain.GiftCard;
import dev.manish.dishpatch.payment.domain.GiftCardEntry;
import dev.manish.dishpatch.payment.domain.GiftCardEntry.Where;
import dev.manish.dishpatch.payment.domain.Payment;
import dev.manish.dishpatch.payment.domain.Refund;
import dev.manish.dishpatch.payment.infrastructure.GiftCardEntryRepository;
import dev.manish.dishpatch.payment.infrastructure.GiftCardRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Moves the balances of gift cards (KAN-500). A card is locked last, after the drawer and the
 * order, so two tills that use one card take turns and the second sees what the first one left.
 */
@Component
class GiftCardBalances {

  private final GiftCardRepository cards;
  private final GiftCardEntryRepository entries;

  /**
   * Creates the mover.
   *
   * @param cards finds and locks cards
   * @param entries records what moved
   */
  GiftCardBalances(GiftCardRepository cards, GiftCardEntryRepository entries) {
    this.cards = cards;
    this.entries = entries;
  }

  /**
   * A card that can pay, locked.
   *
   * @param code the code as staff typed it
   * @param currency what is paid in
   * @return the card, with something left on it
   * @throws DomainException with {@link PaymentErrorCode#GIFT_CARD_NOT_FOUND}, {@link
   *     PaymentErrorCode#GIFT_CARD_BLOCKED} or {@link PaymentErrorCode#GIFT_CARD_EMPTY}
   */
  @Transactional(propagation = Propagation.MANDATORY)
  GiftCard lockToPay(String code, Currency currency) {
    GiftCard card =
        requireWorking(
            cards.findLockedByCodeHash(GiftCardCodes.hash(code)).orElseThrow(this::notFound));
    if (!card.getBalance().currency().equals(currency)) {
      throw new DomainException(
          PaymentErrorCode.GIFT_CARD_NOT_FOUND, "This gift card is in another currency.");
    }
    if (card.getBalance().amount().signum() == 0) {
      throw new DomainException(
          PaymentErrorCode.GIFT_CARD_EMPTY, "Nothing is left on this gift card.");
    }
    return card;
  }

  /**
   * A card to put money on or pay out, locked.
   *
   * @param id the card
   * @return the card
   * @throws DomainException with {@link PaymentErrorCode#GIFT_CARD_NOT_FOUND} or {@link
   *     PaymentErrorCode#GIFT_CARD_BLOCKED}
   */
  @Transactional(propagation = Propagation.MANDATORY)
  GiftCard lock(UUID id) {
    return requireWorking(cards.findLockedById(id).orElseThrow(this::notFound));
  }

  /**
   * Takes what a card paid off it.
   *
   * @param card the card, locked
   * @param payment the payment, saved
   */
  @Transactional(propagation = Propagation.MANDATORY)
  void spend(GiftCard card, Payment payment) {
    card.take(payment.getAmount());
    cards.saveAndFlush(card);
    entries.saveAndFlush(GiftCardEntry.spent(card, payment));
  }

  /**
   * Puts money that goes back on a gift card's payment on the card again, or on the one that took
   * its place. Does nothing for any other payment.
   *
   * @param payment the payment
   * @param refund what goes back, saved
   * @param staff who gives it back
   */
  @Transactional(propagation = Propagation.MANDATORY)
  void putBack(Payment payment, Refund refund, StaffMember staff) {
    if (payment.getGiftCardId().isEmpty()) {
      return;
    }
    GiftCard card = lockLatest(payment.getGiftCardId().get());
    card.add(refund.getAmount());
    cards.saveAndFlush(card);
    entries.saveAndFlush(
        GiftCardEntry.putBack(card, refund, where(payment.getLocationId(), staff)));
  }

  /** Who does something at a location, and on which till. */
  static Where where(UUID locationId, StaffMember staff) {
    return new Where(
        locationId, staff.operator() ? null : staff.userId(), staff.till().orElse(null));
  }

  private GiftCard lockLatest(UUID id) {
    GiftCard card = cards.findLockedById(id).orElseThrow(this::notFound);
    while (card.getReplacedBy().isPresent()) {
      card = cards.findLockedById(card.getReplacedBy().get()).orElseThrow(this::notFound);
    }
    return card;
  }

  private GiftCard requireWorking(GiftCard card) {
    if (card.getBlockedAt().isPresent()) {
      throw new DomainException(
          PaymentErrorCode.GIFT_CARD_BLOCKED,
          card.getReplacedBy().isPresent()
              ? "Another card took this one's place. Ask the guest for the new one."
              : "This gift card is blocked because it was lost. Ask a manager.");
    }
    return card;
  }

  /** The refusal for a code or an id that no card has. */
  DomainException notFound() {
    return new DomainException(
        PaymentErrorCode.GIFT_CARD_NOT_FOUND, "No gift card has this code. Type it again.");
  }

  /**
   * An amount in a card's currency.
   *
   * @param amount the amount
   * @param like an amount in that currency
   * @return the amount, in whole cents
   */
  static Money money(BigDecimal amount, Money like) {
    return new Money(amount.setScale(like.currency().getDefaultFractionDigits()), like.currency());
  }
}
