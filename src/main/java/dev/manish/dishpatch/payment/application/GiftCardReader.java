package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.payment.GiftCardSlip;
import dev.manish.dishpatch.payment.GiftCardSlips;
import dev.manish.dishpatch.payment.domain.GiftCard;
import dev.manish.dishpatch.payment.infrastructure.GiftCardRepository;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads a gift card's slip for printing (KAN-500). */
@Service
public class GiftCardReader implements GiftCardSlips {

  private final GiftCardRepository cards;
  private final GiftCardBalances balances;
  private final GiftCardCodes codes;

  /**
   * Creates the reader.
   *
   * @param cards finds cards
   * @param balances names the refusal for an unknown card
   * @param codes reads their codes
   */
  GiftCardReader(GiftCardRepository cards, GiftCardBalances balances, GiftCardCodes codes) {
    this.cards = cards;
    this.balances = balances;
    this.codes = codes;
  }

  @Override
  @Transactional(readOnly = true)
  public GiftCardSlip of(UUID cardId) {
    GiftCard card = cards.findById(cardId).orElseThrow(balances::notFound);
    return new GiftCardSlip(codes.read(card), card.getBalance(), card.getRecipient());
  }
}
