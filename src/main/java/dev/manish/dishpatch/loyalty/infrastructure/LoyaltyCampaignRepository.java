package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.loyalty.domain.Campaign;
import dev.manish.dishpatch.loyalty.domain.LoyaltyCampaign;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Reads and saves the current tenant's campaigns, and sums the points they paid. */
public interface LoyaltyCampaignRepository extends Repository<LoyaltyCampaign, UUID> {

  /**
   * Saves a new or changed campaign and writes it at once, so a missing item fails here.
   *
   * @param campaign the campaign
   * @return the saved campaign
   */
  LoyaltyCampaign saveAndFlush(LoyaltyCampaign campaign);

  /**
   * Finds a campaign by id.
   *
   * @param id the campaign's id
   * @return the campaign, or empty when the current tenant has none with that id
   */
  Optional<LoyaltyCampaign> findById(UUID id);

  /**
   * A page of campaigns that match the filters. The status is worked out in the query, in the same
   * order as {@link Campaign#status}, so a filter by status pages correctly.
   *
   * @param types the types to include
   * @param pattern a {@code LIKE} pattern for the lower-case name, with {@code \} escaping
   * @param statuses the {@link Campaign.Status} names to include
   * @param now the time statuses are worked out at
   * @param pageable the page and its sort
   * @return the campaigns
   */
  @Query(
      """
      select c from LoyaltyCampaign c
       where c.type in :types
         and lower(c.name) like :pattern escape '\\'
         and (case
                when c.archivedAt is not null then 'ARCHIVED'
                when c.endsAt is not null and c.endsAt <= :now then 'ENDED'
                when c.active = false then 'PAUSED'
                when c.startsAt is not null and c.startsAt > :now then 'SCHEDULED'
                else 'ACTIVE'
              end) in :statuses
      """)
  Page<LoyaltyCampaign> search(
      @Param("types") Collection<Campaign.Type> types,
      @Param("pattern") String pattern,
      @Param("statuses") Collection<String> statuses,
      @Param("now") Instant now,
      Pageable pageable);

  /**
   * The campaigns running now: switched on, not archived and inside their dates. Whether one
   * applies to an order, by day, location and tier, is for the rules to say.
   *
   * @param now the time
   * @param limit the most to return
   * @return the campaigns, by name
   */
  @Query(
      """
      select c from LoyaltyCampaign c
       where c.active = true and c.archivedAt is null
         and (c.startsAt is null or c.startsAt <= :now)
         and (c.endsAt is null or c.endsAt > :now)
       order by c.name, c.id
      """)
  List<LoyaltyCampaign> findLive(@Param("now") Instant now, Limit limit);

  /**
   * Whether a campaign that is not archived names a tier as its minimum (KAN-263).
   *
   * @param minTierId the tier
   * @return true when archiving or switching off the tier would strand the campaign
   */
  boolean existsByMinTierIdAndArchivedAtIsNull(UUID minTierId);

  /**
   * How many campaigns are not archived, paused and ended ones included.
   *
   * @return the count
   */
  long countByArchivedAtIsNull();

  /**
   * Some campaigns by id, archived ones included, to name them in a member's history.
   *
   * @param ids the campaigns, from one page of history
   * @return the campaigns the tenant has
   */
  @BoundedResult("the campaigns named on one page of a member's history")
  List<LoyaltyCampaign> findByIdIn(Collection<UUID> ids);

  /**
   * The points each of some campaigns paid and the members they reached, from the ledger.
   *
   * @param campaignIds the campaigns, a page of them
   * @return one row per campaign that paid anything; the others are left out
   */
  @BoundedResult("one row per campaign of the page asked for")
  @Query(
      """
      select e.campaignId, sum(e.points), count(distinct e.memberId)
        from LedgerEntry e
       where e.campaignId in :campaignIds
       group by e.campaignId
      """)
  List<Reach> reach(@Param("campaignIds") Collection<UUID> campaignIds);

  /**
   * What a campaign paid.
   *
   * @param campaignId the campaign
   * @param points the points on every row that names it, reversals included
   * @param members the members those rows belong to
   */
  record Reach(UUID campaignId, long points, long members) {}
}
