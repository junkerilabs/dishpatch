package dev.manish.dishpatch.payment;

import java.util.UUID;

/** Reads gift cards for printing (KAN-500). */
public interface GiftCardSlips {

  /**
   * What a card's slip says now.
   *
   * @param cardId a card of the current tenant
   * @return the slip
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@link
   *     PaymentErrorCode#GIFT_CARD_NOT_FOUND}
   */
  GiftCardSlip of(UUID cardId);
}
