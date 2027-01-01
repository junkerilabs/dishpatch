package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.payment.GiftCardGift;
import dev.manish.dishpatch.payment.GiftCardGifts;
import dev.manish.dishpatch.payment.GiftCardSlip;
import dev.manish.dishpatch.payment.GiftCardSlips;
import dev.manish.dishpatch.payment.domain.GiftCard;
import dev.manish.dishpatch.payment.domain.GiftCardPurchase;
import dev.manish.dishpatch.payment.infrastructure.GiftCardPurchaseRepository;
import dev.manish.dishpatch.payment.infrastructure.GiftCardRepository;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads a gift card's slip for printing (KAN-500). */
@Service
public class GiftCardReader implements GiftCardSlips, GiftCardGifts {

  private final GiftCardRepository cards;
  private final GiftCardPurchaseRepository purchases;
  private final GiftCardBalances balances;
  private final GiftCardCodes codes;

  /**
   * Creates the reader.
   *
   * @param cards finds cards
   * @param purchases finds what guests bought on the website
   * @param balances names the refusal for an unknown card
   * @param codes reads their codes
   */
  GiftCardReader(
      GiftCardRepository cards,
      GiftCardPurchaseRepository purchases,
      GiftCardBalances balances,
      GiftCardCodes codes) {
    this.cards = cards;
    this.purchases = purchases;
    this.balances = balances;
    this.codes = codes;
  }

  @Override
  @Transactional(readOnly = true)
  public GiftCardSlip of(UUID cardId) {
    GiftCard card = cards.findById(cardId).orElseThrow(balances::notFound);
    return new GiftCardSlip(codes.read(card), card.getBalance(), card.getRecipient());
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<GiftCardGift> find(UUID purchaseId) {
    return purchases
        .findById(purchaseId)
        .flatMap(purchase ->
            purchase
                .getGiftCardId()
                .flatMap(cards::findById)
                .filter(card -> card.getBlockedAt().isEmpty())
                .map(card -> gift(purchase, card)));
  }

  private GiftCardGift gift(GiftCardPurchase purchase, GiftCard card) {
    return new GiftCardGift(
        purchase.getLocationId(),
        codes.read(card),
        purchase.getAmount(),
        purchase.getPaidAt().orElseThrow(),
        purchase.getBuyer().name(),
        purchase.getBuyer().email(),
        purchase
            .getGift()
            .map(to ->
                new GiftCardGift.Recipient(
                    to.name(), to.email(), Optional.ofNullable(to.message()))));
  }
}
