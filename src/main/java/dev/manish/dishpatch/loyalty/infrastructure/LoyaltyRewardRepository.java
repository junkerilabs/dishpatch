package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.LoyaltyReward;
import dev.manish.dishpatch.loyalty.domain.Reward;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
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
   * Finds a reward and locks it until the transaction ends, so redemptions of one reward run one at
   * a time and each counts the ones committed before it against the reward's caps.
   *
   * @param id the reward's id
   * @return the reward, or empty when the current tenant has none with that id
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<LoyaltyReward> findLockedById(UUID id);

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
      select e.rewardId, count(e)
        from LedgerEntry e
       where e.rewardId in :rewardIds and e.entryType = :redeem
         and not exists (select x.id from LedgerEntry x where x.reversesEntryId = e.id)
       group by e.rewardId
      """)
  List<Redemptions> redemptions(
      @Param("rewardIds") Collection<UUID> rewardIds, @Param("redeem") LedgerEntry.Type redeem);

  /**
   * The rewards members may be offered now: switched on, not archived and inside their dates, by
   * display order, then cost.
   *
   * @param now the time
   * @param limit the most to return
   * @return the rewards
   */
  @Query(
      """
      select r from LoyaltyReward r
       where r.active = true and r.archivedAt is null
         and (r.startsAt is null or r.startsAt <= :now)
         and (r.endsAt is null or r.endsAt > :now)
       order by r.displayOrder, r.pointsCost, r.id
      """)
  List<LoyaltyReward> findLive(@Param("now") Instant now, Limit limit);

  /**
   * Whether a reward that is not archived names a tier as its minimum (KAN-263).
   *
   * @param minTierId the tier
   * @return true when archiving or switching off the tier would strand the reward
   */
  boolean existsByMinTierIdAndArchivedAtIsNull(UUID minTierId);

  /**
   * How many rewards are not archived, paused and ended ones included.
   *
   * @return the count
   */
  long countByArchivedAtIsNull();

  /**
   * Some rewards by id, archived ones included, to name them in a member's history.
   *
   * @param ids the rewards, from one page of history
   * @return the rewards the tenant has
   */
  @BoundedResult("the rewards named on one page of a member's history")
  List<LoyaltyReward> findByIdIn(Collection<UUID> ids);

  /**
   * How often one member redeemed each of some rewards, not counting redemptions given back.
   *
   * @param memberId the member
   * @param rewardIds the rewards, at most one catalog's worth
   * @param redeem the ledger type of a redemption
   * @return one count per reward the member redeemed; the others are left out
   */
  @BoundedResult("one row per reward of the catalog asked for")
  @Query(
      """
      select e.rewardId, count(e)
        from LedgerEntry e
       where e.memberId = :memberId and e.rewardId in :rewardIds and e.entryType = :redeem
         and not exists (select x.id from LedgerEntry x where x.reversesEntryId = e.id)
       group by e.rewardId
      """)
  List<Redemptions> memberRedemptions(
      @Param("memberId") UUID memberId,
      @Param("rewardIds") Collection<UUID> rewardIds,
      @Param("redeem") LedgerEntry.Type redeem);

  /**
   * How often a reward was redeemed.
   *
   * @param rewardId the reward
   * @param count redemptions not given back
   */
  record Redemptions(UUID rewardId, long count) {}
}
