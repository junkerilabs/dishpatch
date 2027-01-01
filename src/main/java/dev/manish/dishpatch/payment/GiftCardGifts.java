package dev.manish.dishpatch.payment;

import java.util.Optional;
import java.util.UUID;

/** Reads the gift cards that guests bought on the website, for their emails (KAN-500). */
public interface GiftCardGifts {

  /**
   * A gift card that was paid for.
   *
   * @param purchaseId a purchase of the current tenant
   * @return what its emails say, or empty when it isn't paid or its card was replaced or blocked
   */
  Optional<GiftCardGift> find(UUID purchaseId);
}
