package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.GiftCardEntry;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.Query;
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

  /**
   * What one staff member paid out of gift cards in a window, for the managers' cumulative limit
   * (KAN-254).
   *
   * @param person who paid it out
   * @param currency only cards in this currency
   * @param from the window's start, included
   * @param to the window's end, excluded
   * @return the total, zero when there is none
   */
  @Query(
      """
      select coalesce(-sum(e.amount), 0) from GiftCardEntry e, GiftCard c
      where c.id = e.giftCardId and c.currency = :currency
        and e.person = :person and e.kind = GiftCardEntryKind.PAID_OUT
        and e.createdAt >= :from and e.createdAt < :to
      """)
  BigDecimal sumPaidOutBetween(UUID person, String currency, Instant from, Instant to);
}
