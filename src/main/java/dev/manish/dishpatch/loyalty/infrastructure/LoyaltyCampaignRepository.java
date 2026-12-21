package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.loyalty.domain.Campaign;
import dev.manish.dishpatch.loyalty.domain.LoyaltyCampaign;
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
   * The points each of some campaigns paid and the members they reached, from the ledger.
   *
   * @param campaignIds the campaigns, a page of them
   * @return one row per campaign that paid anything; the others are left out
   */
  @BoundedResult("one row per campaign of the page asked for")
  @Query(
      """
      select new dev.manish.dishpatch.loyalty.infrastructure.LoyaltyCampaignRepository$Reach(
             e.campaignId, sum(e.points), count(distinct e.memberId))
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
