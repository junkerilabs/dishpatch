package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.GiftCardPurchase;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.Repository;

/** The gift cards that guests of the current tenant buy on the website. */
public interface GiftCardPurchaseRepository extends Repository<GiftCardPurchase, UUID> {

  /**
   * Saves a purchase and writes it now.
   *
   * @param purchase the purchase
   * @return the saved row
   */
  GiftCardPurchase saveAndFlush(GiftCardPurchase purchase);

  /**
   * A purchase.
   *
   * @param id its id
   * @return it, or empty
   */
  Optional<GiftCardPurchase> findById(UUID id);

  /**
   * A purchase, locked until the transaction ends, so that one payment makes one card.
   *
   * @param id its id
   * @return it, or empty
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<GiftCardPurchase> findLockedById(UUID id);

  /**
   * The purchase that a website's request started.
   *
   * @param requestKey the website's own key for it
   * @return it, or empty when the request is new
   */
  Optional<GiftCardPurchase> findByRequestKey(String requestKey);

  /**
   * The purchase that a provider's payment pays for.
   *
   * @param externalId the provider's id
   * @return it, or empty
   */
  Optional<GiftCardPurchase> findByExternalId(String externalId);

  /**
   * The purchase that made a card.
   *
   * @param giftCardId the card
   * @return it, or empty for a card that a till sold
   */
  Optional<GiftCardPurchase> findByGiftCardId(UUID giftCardId);

  /**
   * The purchase that made a card, locked until the transaction ends.
   *
   * @param giftCardId the card
   * @return it, or empty for a card that a till sold
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<GiftCardPurchase> findLockedByGiftCardId(UUID giftCardId);
}
