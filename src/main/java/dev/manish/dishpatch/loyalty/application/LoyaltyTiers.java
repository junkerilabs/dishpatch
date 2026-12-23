package dev.manish.dishpatch.loyalty.application;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.loyalty.domain.LoyaltyTier;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyCampaignRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyRewardRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyTierRepository;
import dev.manish.dishpatch.loyalty.infrastructure.MemberTiers;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The program's tiers for owners (KAN-130): create, change, put in a new order by moving their
 * thresholds, and archive. Names and thresholds are unique among the tiers that are not archived;
 * the database's unique indexes are the check, so two requests cannot both win. Every change is
 * audited and schedules a refresh of members' tiers in the background ({@link TierRefresh}). Every
 * change evicts the cached public program ({@link LoyaltyProgram}).
 */
@Service
public class LoyaltyTiers {

  /** The most tiers that are not archived a program may have. */
  public static final int MAX_TIERS = 20;

  private static final String TARGET = "loyalty_tier";
  private static final String NAME_INDEX = "uq_loyalty_tiers_tenant_id_lower_name";
  private static final String THRESHOLD_INDEX = "uq_loyalty_tiers_tenant_id_min_points";

  private final LoyaltyTierRepository tiers;
  private final LoyaltyRewardRepository rewards;
  private final LoyaltyCampaignRepository campaigns;
  private final MemberTiers members;
  private final SchedulerClient scheduler;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param tiers reads and saves tiers
   * @param rewards checks whether a reward still names a tier as its minimum
   * @param campaigns checks whether a campaign still names a tier as its minimum
   * @param members counts the members each tier's points reach
   * @param scheduler schedules tier refreshes
   * @param events records each change in the audit log
   * @param clock the time of a change
   */
  public LoyaltyTiers(
      LoyaltyTierRepository tiers,
      LoyaltyRewardRepository rewards,
      LoyaltyCampaignRepository campaigns,
      MemberTiers members,
      SchedulerClient scheduler,
      ApplicationEventPublisher events,
      Clock clock) {
    this.tiers = tiers;
    this.rewards = rewards;
    this.campaigns = campaigns;
    this.members = members;
    this.scheduler = scheduler;
    this.events = events;
    this.clock = clock;
  }

  /**
   * A tier as staff see it.
   *
   * @param id the tier's id
   * @param name what members see
   * @param minPoints the qualifying points that reach it
   * @param earnMultiplier what it multiplies an order's points by
   * @param benefits what members are told they get, or {@code null}
   * @param active whether members can reach it
   * @param archivedAt when it was archived, or {@code null}
   * @param memberCount the members whose points reach it, as of the last refresh
   * @param version the optimistic-lock version
   */
  public record TierView(
      UUID id,
      String name,
      int minPoints,
      BigDecimal earnMultiplier,
      String benefits,
      boolean active,
      Instant archivedAt,
      long memberCount,
      long version) {}

  /**
   * A tier's details, already checked by the request's validation.
   *
   * @param name what members see, 1 to 50 characters
   * @param minPoints the qualifying points that reach it, zero or more
   * @param earnMultiplier what it multiplies an order's points by, 1 to 10
   * @param benefits what members are told they get, or {@code null}
   * @param active whether members can reach it
   */
  public record TierDraft(
      String name, int minPoints, BigDecimal earnMultiplier, String benefits, boolean active) {}

  /**
   * A page of tiers with the members each one's points reach.
   *
   * @param includeArchived whether to include archived tiers
   * @param pageable the page, already checked against the sort allow-list
   * @return the tiers
   */
  @Transactional(readOnly = true)
  public Page<TierView> list(boolean includeArchived, Pageable pageable) {
    Page<LoyaltyTier> page =
        includeArchived ? tiers.findAllBy(pageable) : tiers.findByArchivedAtIsNull(pageable);
    Map<UUID, Long> counts = members.countByTier(page.map(LoyaltyTier::getId).getContent());
    return page.map(tier -> view(tier, counts.getOrDefault(tier.getId(), 0L)));
  }

  /**
   * One tier, archived or not.
   *
   * @param id the tier's id
   * @return the tier
   * @throws DomainException {@code NOT_FOUND} when the tenant has no such tier
   */
  @Transactional(readOnly = true)
  public TierView get(UUID id) {
    return counted(load(id));
  }

  /**
   * Adds a tier.
   *
   * @param draft the tier
   * @return the new tier
   * @throws DomainException {@code LOYALTY_TIER_LIMIT}, {@code LOYALTY_TIER_NAME_TAKEN} or {@code
   *     LOYALTY_TIER_THRESHOLD_TAKEN}
   */
  @Transactional
  @CacheEvict(cacheNames = LoyaltyProgram.CACHE, allEntries = true)
  public TierView create(TierDraft draft) {
    // A guard against runaway set-ups, not an invariant: two owners adding a tier at the same
    // moment can leave one over the limit, which is harmless, so the count is not locked.
    if (tiers.countByArchivedAtIsNull() >= MAX_TIERS) {
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_TIER_LIMIT,
          "A program can have at most %d tiers.".formatted(MAX_TIERS));
    }
    LoyaltyTier tier =
        LoyaltyTier.create(
            draft.name(), draft.minPoints(), draft.earnMultiplier(), draft.benefits());
    if (!draft.active()) {
      tier.update(draft.name(), draft.minPoints(), draft.earnMultiplier(), draft.benefits(), false);
    }
    return changed("LOYALTY_TIER_CREATED", save(tier), draft.active());
  }

  /**
   * Replaces a tier's details. Moving thresholds is how tiers are put in a new order; two tiers
   * cannot swap thresholds in one step, because each change must leave them unique.
   *
   * @param id the tier's id
   * @param precondition the version the caller read
   * @param draft the new details
   * @return the tier after the change
   * @throws DomainException {@code NOT_FOUND}, {@code PRECONDITION_FAILED}, {@code
   *     LOYALTY_ARCHIVED}, {@code LOYALTY_TIER_NAME_TAKEN} or {@code LOYALTY_TIER_THRESHOLD_TAKEN}
   */
  @Transactional
  @CacheEvict(cacheNames = LoyaltyProgram.CACHE, allEntries = true)
  public TierView update(UUID id, IfMatch precondition, TierDraft draft) {
    LoyaltyTier tier = loadLocked(id);
    precondition.check(tier.getVersion());
    if (tier.isArchived()) {
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_ARCHIVED, "An archived tier cannot be changed.");
    }
    // Only a threshold or an on/off change moves members between tiers; a new name, benefits or
    // multiplier does not, and a refresh locks every member row in batches.
    if (tier.isActive() && !draft.active()) {
      requireNotReferenced(tier.getId());
    }
    boolean movesMembers =
        tier.getMinPoints() != draft.minPoints() || tier.isActive() != draft.active();
    tier.update(
        draft.name(), draft.minPoints(), draft.earnMultiplier(), draft.benefits(), draft.active());
    return changed("LOYALTY_TIER_UPDATED", save(tier), movesMembers);
  }

  /**
   * Archives a tier. Members it reached fall to the tier their points reach without it when the
   * background refresh runs; until then the rules already treat it as inactive, and a staff
   * override to it gives way to the computed tier.
   *
   * @param id the tier's id
   * @param precondition the version the caller read
   * @throws DomainException {@code NOT_FOUND} or {@code PRECONDITION_FAILED}
   */
  @Transactional
  @CacheEvict(cacheNames = LoyaltyProgram.CACHE, allEntries = true)
  public void archive(UUID id, IfMatch precondition) {
    LoyaltyTier tier = loadLocked(id);
    precondition.check(tier.getVersion());
    if (tier.isArchived()) {
      return;
    }
    requireNotReferenced(tier.getId());
    boolean wasActive = tier.isActive();
    tier.archive(clock.instant());
    changed("LOYALTY_TIER_ARCHIVED", save(tier), wasActive);
  }

  /**
   * Refuses to archive or switch off a tier a live reward or campaign names as its minimum, so
   * staff reassign the gate first instead of unlocking it for everyone (KAN-263).
   */
  private void requireNotReferenced(UUID tierId) {
    if (rewards.existsByMinTierIdAndArchivedAtIsNull(tierId)
        || campaigns.existsByMinTierIdAndArchivedAtIsNull(tierId)) {
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_TIER_IN_USE,
          """
          A reward or campaign still names this tier as its minimum; point it at another tier \
          or archive it first.\
          """);
    }
  }

  private TierView changed(String action, LoyaltyTier tier, boolean movesMembers) {
    events.publishEvent(
        new AuditEvent(action, AuditEvent.Outcome.SUCCESS, null, TARGET, tier.getId().toString()));
    if (movesMembers) {
      RetierTask.schedule(scheduler, clock.instant());
    }
    return counted(tier);
  }

  private TierView counted(LoyaltyTier tier) {
    return view(tier, members.countByTier(List.of(tier.getId())).getOrDefault(tier.getId(), 0L));
  }

  private LoyaltyTier load(UUID id) {
    return tiers
        .findById(id)
        .orElseThrow(
            () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No tier %s".formatted(id)));
  }

  /**
   * Loads a tier with its row locked, so a reward or campaign saved at the same moment cannot name
   * it between the reference check and the change (KAN-263).
   */
  private LoyaltyTier loadLocked(UUID id) {
    return tiers
        .findLockedById(id)
        .orElseThrow(
            () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No tier %s".formatted(id)));
  }

  private LoyaltyTier save(LoyaltyTier tier) {
    try {
      return tiers.saveAndFlush(tier);
    } catch (DataIntegrityViolationException e) {
      if (e.getCause() instanceof ConstraintViolationException violation) {
        if (NAME_INDEX.equals(violation.getConstraintName())) {
          throw new DomainException(
              LoyaltyErrorCode.LOYALTY_TIER_NAME_TAKEN, "Another tier is called that.");
        }
        if (THRESHOLD_INDEX.equals(violation.getConstraintName())) {
          throw new DomainException(
              LoyaltyErrorCode.LOYALTY_TIER_THRESHOLD_TAKEN,
              "Another tier starts at %d points.".formatted(tier.getMinPoints()));
        }
      }
      throw e;
    }
  }

  private static TierView view(LoyaltyTier tier, long memberCount) {
    return new TierView(
        tier.getId(),
        tier.getName(),
        tier.getMinPoints(),
        tier.getEarnMultiplier(),
        tier.getBenefits().orElse(null),
        tier.isActive(),
        tier.getArchivedAt().orElse(null),
        memberCount,
        tier.getVersion());
  }
}
