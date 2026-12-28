package dev.manish.dishpatch.loyalty.application;

import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.loyalty.domain.Campaign;
import dev.manish.dishpatch.loyalty.domain.LoyaltyCampaign;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyCampaignRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyCampaignRepository.Reach;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Campaigns for owners (KAN-131): create, change, archive and restore. Campaigns may overlap; the
 * rules engine decides what an order gets when several apply (ADR 0018), so nothing here refuses an
 * overlap. Archived campaigns stay in the database, so the bonuses they paid keep pointing at them;
 * a restored campaign comes back paused. Every change is audited. Every change evicts the cached
 * public program ({@link LoyaltyProgram}).
 *
 * <p>Start and end are instants: the UI turns the restaurant's local dates into them. Days of the
 * week are matched in the time zone of the location an order is placed at.
 */
@Service
public class LoyaltyCampaigns {

  /** The most campaigns that are not archived a program may have: as many as the rules read. */
  public static final int MAX_CAMPAIGNS = ProgramReads.CATALOG_LIMIT;

  private static final String TARGET = "loyalty_campaign";
  private static final String ITEM_KEY = "fk_loyalty_campaign_scopes_tenant_id_menu_item_id";

  /** What a list shows when no status is asked for: everything but archived campaigns. */
  private static final Set<Campaign.Status> UNARCHIVED =
      EnumSet.complementOf(EnumSet.of(Campaign.Status.ARCHIVED));

  private final LoyaltyCampaignRepository campaigns;
  private final CatalogReferences references;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param campaigns reads and saves campaigns
   * @param references checks the tier, locations and items a campaign names
   * @param events records each change in the audit log
   * @param clock the time statuses and changes are worked out at
   */
  public LoyaltyCampaigns(
      LoyaltyCampaignRepository campaigns,
      CatalogReferences references,
      ApplicationEventPublisher events,
      Clock clock) {
    this.campaigns = campaigns;
    this.references = references;
    this.events = events;
    this.clock = clock;
  }

  /**
   * A campaign as staff see it.
   *
   * @param id the campaign's id
   * @param details what it gives, where and when
   * @param archivedAt when it was archived, or {@code null}
   * @param status where it stands now
   * @param pointsAwarded the points it paid, less any taken back
   * @param membersReached the members it paid
   * @param version the optimistic-lock version
   */
  public record CampaignView(
      UUID id,
      LoyaltyCampaign.Details details,
      Instant archivedAt,
      Campaign.Status status,
      long pointsAwarded,
      long membersReached,
      long version) {}

  /**
   * What to list.
   *
   * @param statuses the statuses to include; empty for every status but archived
   * @param types the types to include; empty for every type
   * @param search text the name contains, or {@code null}
   */
  public record CampaignFilter(
      Set<Campaign.Status> statuses, Set<Campaign.Type> types, String search) {

    /** Copies the sets. */
    public CampaignFilter {
      statuses = Set.copyOf(statuses);
      types = Set.copyOf(types);
    }
  }

  /**
   * A page of campaigns that match a filter, with their status and reach.
   *
   * @param filter what to list
   * @param pageable the page, already checked against the sort allow-list
   * @return the campaigns
   */
  @Transactional(readOnly = true)
  public Page<CampaignView> list(CampaignFilter filter, Pageable pageable) {
    Instant now = clock.instant();
    Page<LoyaltyCampaign> page =
        campaigns.search(
            filter.types().isEmpty() ? EnumSet.allOf(Campaign.Type.class) : filter.types(),
            CatalogReferences.containing(filter.search()),
            (filter.statuses().isEmpty() ? UNARCHIVED : filter.statuses())
                .stream().map(Enum::name).toList(),
            now,
            pageable);
    Map<UUID, Reach> reach = reach(page.map(LoyaltyCampaign::getId).getContent());
    return page.map(campaign -> view(campaign, reach.get(campaign.getId()), now));
  }

  /**
   * One campaign, archived or not.
   *
   * @param id the campaign's id
   * @return the campaign
   * @throws DomainException {@code NOT_FOUND} when the tenant has no such campaign
   */
  @Transactional(readOnly = true)
  public CampaignView get(UUID id) {
    return counted(load(id));
  }

  /**
   * Adds a campaign.
   *
   * @param details the campaign
   * @param createdBy the staff member creating it, or {@code null} for a platform operator, whom
   *     the audit log names
   * @return the new campaign
   * @throws DomainException {@code LOYALTY_CAMPAIGN_LIMIT}, {@code LOYALTY_TIER_UNKNOWN}, {@code
   *     LOYALTY_LOCATION_UNKNOWN} or {@code LOYALTY_MENU_ITEM_UNKNOWN}
   */
  @Transactional
  @CacheEvict(cacheNames = LoyaltyProgram.CACHE, allEntries = true)
  public CampaignView create(LoyaltyCampaign.Details details, UUID createdBy) {
    requireRoom();
    check(details);
    return changed("LOYALTY_CAMPAIGN_CREATED", save(LoyaltyCampaign.create(details, createdBy)));
  }

  /**
   * Replaces a campaign's details.
   *
   * @param id the campaign's id
   * @param precondition the version the caller read
   * @param details the new details
   * @return the campaign after the change
   * @throws DomainException {@code NOT_FOUND}, {@code PRECONDITION_FAILED}, {@code
   *     LOYALTY_ARCHIVED}, or one of the reference errors of {@link #create}
   */
  @Transactional
  @CacheEvict(cacheNames = LoyaltyProgram.CACHE, allEntries = true)
  public CampaignView update(UUID id, IfMatch precondition, LoyaltyCampaign.Details details) {
    LoyaltyCampaign campaign = load(id);
    precondition.check(campaign.getVersion());
    if (campaign.isArchived()) {
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_ARCHIVED, "Restore this campaign before changing it.");
    }
    check(details);
    campaign.update(details);
    return changed("LOYALTY_CAMPAIGN_UPDATED", save(campaign));
  }

  /**
   * Archives a campaign. It stops applying; the bonuses it paid keep pointing at it.
   *
   * @param id the campaign's id
   * @param precondition the version the caller read
   * @throws DomainException {@code NOT_FOUND} or {@code PRECONDITION_FAILED}
   */
  @Transactional
  @CacheEvict(cacheNames = LoyaltyProgram.CACHE, allEntries = true)
  public void archive(UUID id, IfMatch precondition) {
    LoyaltyCampaign campaign = load(id);
    precondition.check(campaign.getVersion());
    if (!campaign.isArchived()) {
      campaign.archive(clock.instant());
      changed("LOYALTY_CAMPAIGN_ARCHIVED", save(campaign));
    }
  }

  /**
   * Brings an archived campaign back, paused.
   *
   * @param id the campaign's id
   * @param precondition the version the caller read
   * @return the campaign after the change
   * @throws DomainException {@code NOT_FOUND}, {@code PRECONDITION_FAILED} or {@code
   *     LOYALTY_CAMPAIGN_LIMIT}
   */
  @Transactional
  @CacheEvict(cacheNames = LoyaltyProgram.CACHE, allEntries = true)
  public CampaignView restore(UUID id, IfMatch precondition) {
    LoyaltyCampaign campaign = load(id);
    precondition.check(campaign.getVersion());
    if (!campaign.isArchived()) {
      return counted(campaign);
    }
    requireRoom();
    campaign.restore();
    return changed("LOYALTY_CAMPAIGN_RESTORED", save(campaign));
  }

  /**
   * Refuses one more campaign once the rules would no longer read them all (KAN-280). A guard, not
   * an invariant: two owners adding one at the same moment can leave one over the limit, so the
   * count is not locked.
   */
  private void requireRoom() {
    if (campaigns.countByArchivedAtIsNull() >= MAX_CAMPAIGNS) {
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_CAMPAIGN_LIMIT,
          "A program can have at most %d campaigns. Archive one first.".formatted(MAX_CAMPAIGNS));
    }
  }

  private void check(LoyaltyCampaign.Details details) {
    references.requireTier(details.minTierId());
    references.requireLocations(details.locationIds());
  }

  private CampaignView changed(String action, LoyaltyCampaign campaign) {
    events.publishEvent(
        new AuditEvent(
            action, AuditEvent.Outcome.SUCCESS, null, TARGET, campaign.getId().toString()));
    return counted(campaign);
  }

  private CampaignView counted(LoyaltyCampaign campaign) {
    return view(campaign, reach(List.of(campaign.getId())).get(campaign.getId()), clock.instant());
  }

  private Map<UUID, Reach> reach(List<UUID> campaignIds) {
    if (campaignIds.isEmpty()) {
      return Map.of();
    }
    return campaigns.reach(campaignIds).stream()
        .collect(Collectors.toUnmodifiableMap(Reach::campaignId, Function.identity()));
  }

  /** The campaign with its reach, or none paid yet for a {@code null} reach. */
  private static CampaignView view(LoyaltyCampaign campaign, Reach reach, Instant now) {
    // The status needs no tier, so none is loaded.
    return new CampaignView(
        campaign.getId(),
        campaign.details(),
        campaign.getArchivedAt().orElse(null),
        campaign.toCampaign(null).status(now),
        reach == null ? 0 : reach.points(),
        reach == null ? 0 : reach.members(),
        campaign.getVersion());
  }

  private LoyaltyCampaign load(UUID id) {
    return campaigns
        .findById(id)
        .orElseThrow(
            () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No campaign %s".formatted(id)));
  }

  private LoyaltyCampaign save(LoyaltyCampaign campaign) {
    try {
      return campaigns.saveAndFlush(campaign);
    } catch (DataIntegrityViolationException e) {
      throw references.unknownItem(e, ITEM_KEY);
    }
  }
}
