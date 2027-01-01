package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.GiftCardEntry;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.repository.Repository;

/** What moved the balances of the current tenant's gift cards. */
public interface GiftCardEntryRepository extends Repository<GiftCardEntry, UUID> {

  /**
   * Saves an entry and writes it now.
   *
   * @param entry the entry
   * @return the saved row
   */
  GiftCardEntry saveAndFlush(GiftCardEntry entry);

  /**
   * What some payments left on the cards that made them.
   *
   * @param paymentIds the payments
   * @return one entry for each payment with a gift card
   */
  @BoundedResult("one for each payment")
  List<GiftCardEntry> findByPaymentIdIn(Collection<UUID> paymentIds);

  /**
   * What happened to a card.
   *
   * @param giftCardId the card
   * @param most how many at most
   * @return the entries, newest first
   */
  @BoundedResult("the caller gives the most")
  List<GiftCardEntry> findByGiftCardIdOrderByCreatedAtDescIdDesc(UUID giftCardId, Limit most);
}
