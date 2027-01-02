package dev.manish.dishpatch.payment.infrastructure;

import dev.manish.dishpatch.payment.domain.GiftCard;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** The gift cards of the current tenant. */
public interface GiftCardRepository extends Repository<GiftCard, UUID> {

  /**
   * Saves a card and writes it now.
   *
   * @param card the card
   * @return the saved row
   */
  GiftCard saveAndFlush(GiftCard card);

  /**
   * A card.
   *
   * @param id its id
   * @return it, or empty
   */
  Optional<GiftCard> findById(UUID id);

  /**
   * The card with a code.
   *
   * @param codeHash the code's hash
   * @return it, or empty
   */
  Optional<GiftCard> findByCodeHash(String codeHash);

  /**
   * The card with a code, locked until the transaction ends, so that its balance stays what it is.
   *
   * @param codeHash the code's hash
   * @return it, or empty
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<GiftCard> findLockedByCodeHash(String codeHash);

  /**
   * A card, locked until the transaction ends.
   *
   * @param id its id
   * @return it, or empty
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<GiftCard> findLockedById(UUID id);

  /**
   * Whether the tenant has a card.
   *
   * @param id the card
   * @return true when it does
   */
  boolean existsById(UUID id);

  /**
   * Whether any card has more left than an amount.
   *
   * @param amount the amount
   * @return true when one has
   */
  boolean existsByBalanceGreaterThan(BigDecimal amount);

  /**
   * Pages the cards.
   *
   * @param lastFour the end of the code to look for, or {@code null}
   * @param pattern a lower-case {@code LIKE} pattern, with {@code \\} as the escape, for whom the
   *     card is for, or {@code null}; either one matches, and every card does with neither
   * @param blocked only blocked cards, only those that pay, or both for {@code null}
   * @param pageable the page and its order
   * @return the cards
   */
  @Query(
      """
      select c from GiftCard c
       where (:pattern is null or c.lastFour = :lastFour
              or lower(c.recipient) like :pattern escape '\\')
         and (:blocked is null
              or :blocked = true and c.blockedAt is not null
              or :blocked = false and c.blockedAt is null)
      """)
  Page<GiftCard> search(
      @Nullable String lastFour,
      @Nullable String pattern,
      @Nullable Boolean blocked,
      Pageable pageable);
}
