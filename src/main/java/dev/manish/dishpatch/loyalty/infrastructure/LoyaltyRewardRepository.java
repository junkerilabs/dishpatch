package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.LoyaltyReward;
import dev.manish.dishpatch.loyalty.domain.Reward;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * Reads and saves the current tenant's rewards, and counts their redemptions that were not given
 * back.
 */
public interface LoyaltyRewardRepository extends Repository<LoyaltyReward, UUID> {

  /**
   * Saves a new or changed reward and writes it at once, so a missing item fails here.
   *
   * @param reward the reward
   * @return the saved reward
   */
  LoyaltyReward saveAndFlush(LoyaltyReward reward);

  /**
   * Finds a reward by id.
   *
   * @param id the reward's id
   * @return the reward, or empty when the current tenant has none with that id
   */
  Optional<LoyaltyReward> findById(UUID id);

  /**
   * A page of rewards that match the filters. The status is worked out in the query, in the same
   * order as {@link Reward#status}, so a filter by status pages correctly.
   *
   * @param types the types to include
   * @param pattern a {@code LIKE} pattern for the lower-case name, with {@code \} escaping
   * @param statuses the {@link Reward.Status} names to include
   * @param now the time statuses are worked out at
   * @param redeem the ledger type of a redemption
   * @param pageable the page and its sort
   * @return the rewards
   */
  @Query(
      """
      select r from LoyaltyReward r
       where r.type in :types
         and lower(r.name) like :pattern escape '\\'
         and (case
                when r.archivedAt is not null then 'ARCHIVED'
                when r.endsAt is not null and r.endsAt <= :now then 'EXPIRED'
                when r.maxRedemptions is not null
                     and (select count(e) from LedgerEntry e
                           where e.rewardId = r.id and e.entryType = :redeem
                             and not exists (select x.id from LedgerEntry x
                                              where x.reversesEntryId = e.id))
                         >= r.maxRedemptions then 'SOLD_OUT'
                when r.active = false then 'PAUSED'
                when r.startsAt is not null and r.startsAt > :now then 'SCHEDULED'
                else 'ACTIVE'
              end) in :statuses
      """)
  Page<LoyaltyReward> search(
      @Param("types") Collection<Reward.Type> types,
      @Param("pattern") String pattern,
      @Param("statuses") Collection<String> statuses,
      @Param("now") Instant now,
      @Param("redeem") LedgerEntry.Type redeem,
      Pageable pageable);

  /**
   * How often each of some rewards was redeemed, not counting redemptions given back.
   *
   * @param rewardIds the rewards, a page of them
   * @param redeem the ledger type of a redemption
   * @return one count per reward that was redeemed; rewards never redeemed are left out
   */
  @BoundedResult("one row per reward of the page asked for")
  @Query(
      """
      select new dev.manish.dishpatch.loyalty.infrastructure.LoyaltyRewardRepository$Redemptions(
             e.rewardId, count(e))
        from LedgerEntry e
       where e.rewardId in :rewardIds and e.entryType = :redeem
         and not exists (select x.id from LedgerEntry x where x.reversesEntryId = e.id)
       group by e.rewardId
      """)
  List<Redemptions> redemptions(
      @Param("rewardIds") Collection<UUID> rewardIds, @Param("redeem") LedgerEntry.Type redeem);

  /**
   * How often a reward was redeemed.
   *
   * @param rewardId the reward
   * @param count redemptions not given back
   */
  record Redemptions(UUID rewardId, long count) {}
}
