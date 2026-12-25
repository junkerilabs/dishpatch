package dev.manish.dishpatch.loyalty.application;

import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.LoyaltyReward;
import dev.manish.dishpatch.loyalty.domain.Reward;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyRewardRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyRewardRepository.Redemptions;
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
import java.util.stream.Collectors;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The rewards catalog for owners (KAN-129): create, change, archive and restore. Archived rewards
 * stay in the database, so past redemptions keep pointing at them; a restored reward comes back
 * paused. Every change is audited.
 *
 * <p>Every change evicts the cached public program ({@link LoyaltyProgram}), so it shows the change
 * at once.
 */
@Service
public class LoyaltyRewards {

  /** The most rewards that are not archived a program may have: as many as the rules read. */
  public static final int MAX_REWARDS = ProgramReads.CATALOG_LIMIT;

  private static final String TARGET = "loyalty_reward";
  private static final String ITEM_KEY = "fk_loyalty_rewards_tenant_id_menu_item_id";

  /** What a list shows when no status is asked for: everything but archived rewards. */
  private static final Set<Reward.Status> UNARCHIVED =
      EnumSet.complementOf(EnumSet.of(Reward.Status.ARCHIVED));

  private final LoyaltyRewardRepository rewards;
  private final CatalogReferences references;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param rewards reads and saves rewards
   * @param references checks the tier, locations and item a reward names
   * @param events records each change in the audit log
   * @param clock the time statuses and changes are worked out at
   */
  public LoyaltyRewards(
      LoyaltyRewardRepository rewards,
      CatalogReferences references,
      ApplicationEventPublisher events,
      Clock clock) {
    this.rewards = rewards;
    this.references = references;
    this.events = events;
    this.clock = clock;
  }

  /**
   * A reward as staff see it.
   *
   * @param id the reward's id
   * @param details what it is and when it is offered
   * @param archivedAt when it was archived, or {@code null}
   * @param status where it stands now
   * @param redemptionCount its redemptions that were not given back
   * @param version the optimistic-lock version
   */
  public record RewardView(
      UUID id,
      LoyaltyReward.Details details,
      Instant archivedAt,
      Reward.Status status,
      long redemptionCount,
      long version) {}

  /**
   * What to list.
   *
   * @param statuses the statuses to include; empty for every status but archived
   * @param types the types to include; empty for every type
   * @param search text the name contains, or {@code null}
   */
  public record RewardFilter(Set<Reward.Status> statuses, Set<Reward.Type> types, String search) {

    /** Copies the sets. */
    public RewardFilter {
      statuses = Set.copyOf(statuses);
      types = Set.copyOf(types);
    }
  }

  /**
   * A page of rewards that match a filter, with their status and redemptions.
   *
   * @param filter what to list
   * @param pageable the page, already checked against the sort allow-list
   * @return the rewards
   */
  @Transactional(readOnly = true)
  public Page<RewardView> list(RewardFilter filter, Pageable pageable) {
    Instant now = clock.instant();
    Page<LoyaltyReward> page =
        rewards.search(
            filter.types().isEmpty() ? EnumSet.allOf(Reward.Type.class) : filter.types(),
            CatalogReferences.containing(filter.search()),
            (filter.statuses().isEmpty() ? UNARCHIVED : filter.statuses())
                .stream().map(Enum::name).toList(),
            now,
            LedgerEntry.Type.REDEEM,
            pageable);
    Map<UUID, Long> counts = redemptions(page.map(LoyaltyReward::getId).getContent());
    return page.map(reward -> view(reward, counts.getOrDefault(reward.getId(), 0L), now));
  }

  /**
   * One reward, archived or not.
   *
   * @param id the reward's id
   * @return the reward
   * @throws DomainException {@code NOT_FOUND} when the tenant has no such reward
   */
  @Transactional(readOnly = true)
  public RewardView get(UUID id) {
    return counted(load(id));
  }

  /**
   * Adds a reward.
   *
   * @param details the reward
   * @return the new reward
   * @throws DomainException {@code LOYALTY_REWARD_LIMIT}, {@code LOYALTY_TIER_UNKNOWN}, {@code
   *     LOYALTY_LOCATION_UNKNOWN} or {@code LOYALTY_MENU_ITEM_UNKNOWN}
   */
  @Transactional
  @CacheEvict(cacheNames = LoyaltyProgram.CACHE, allEntries = true)
  public RewardView create(LoyaltyReward.Details details) {
    requireRoom();
    check(details);
    return changed("LOYALTY_REWARD_CREATED", save(LoyaltyReward.create(details)));
  }

  /**
   * Replaces a reward's details.
   *
   * @param id the reward's id
   * @param precondition the version the caller read
   * @param details the new details
   * @return the reward after the change
   * @throws DomainException {@code NOT_FOUND}, {@code PRECONDITION_FAILED}, {@code
   *     LOYALTY_ARCHIVED}, or one of the reference errors of {@link #create}
   */
  @Transactional
  @CacheEvict(cacheNames = LoyaltyProgram.CACHE, allEntries = true)
  public RewardView update(UUID id, IfMatch precondition, LoyaltyReward.Details details) {
    LoyaltyReward reward = load(id);
    precondition.check(reward.getVersion());
    if (reward.isArchived()) {
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_ARCHIVED, "Restore this reward before changing it.");
    }
    check(details);
    reward.update(details);
    return changed("LOYALTY_REWARD_UPDATED", save(reward));
  }

  /**
   * Archives a reward. Members can no longer buy it; past redemptions keep pointing at it.
   *
   * @param id the reward's id
   * @param precondition the version the caller read
   * @throws DomainException {@code NOT_FOUND} or {@code PRECONDITION_FAILED}
   */
  @Transactional
  @CacheEvict(cacheNames = LoyaltyProgram.CACHE, allEntries = true)
  public void archive(UUID id, IfMatch precondition) {
    LoyaltyReward reward = load(id);
    precondition.check(reward.getVersion());
    if (!reward.isArchived()) {
      reward.archive(clock.instant());
      changed("LOYALTY_REWARD_ARCHIVED", save(reward));
    }
  }

  /**
   * Brings an archived reward back, paused.
   *
   * @param id the reward's id
   * @param precondition the version the caller read
   * @return the reward after the change
   * @throws DomainException {@code NOT_FOUND}, {@code PRECONDITION_FAILED} or {@code
   *     LOYALTY_REWARD_LIMIT}
   */
  @Transactional
  @CacheEvict(cacheNames = LoyaltyProgram.CACHE, allEntries = true)
  public RewardView restore(UUID id, IfMatch precondition) {
    LoyaltyReward reward = load(id);
    precondition.check(reward.getVersion());
    if (!reward.isArchived()) {
      return counted(reward);
    }
    requireRoom();
    reward.restore();
    return changed("LOYALTY_REWARD_RESTORED", save(reward));
  }

  /**
   * Refuses one more reward once the rules would no longer read them all (KAN-280). A guard, not an
   * invariant: two owners adding one at the same moment can leave one over the limit, so the count
   * is not locked.
   */
  private void requireRoom() {
    if (rewards.countByArchivedAtIsNull() >= MAX_REWARDS) {
      throw new DomainException(
          LoyaltyErrorCode.LOYALTY_REWARD_LIMIT,
          "A program can have at most %d rewards. Archive one first.".formatted(MAX_REWARDS));
    }
  }

  private void check(LoyaltyReward.Details details) {
    references.requireTier(details.minTierId());
    references.requireLocations(details.locationIds());
  }

  private RewardView changed(String action, LoyaltyReward reward) {
    events.publishEvent(
        new AuditEvent(
            action, AuditEvent.Outcome.SUCCESS, null, TARGET, reward.getId().toString()));
    return counted(reward);
  }

  private RewardView counted(LoyaltyReward reward) {
    return view(
        reward,
        redemptions(List.of(reward.getId())).getOrDefault(reward.getId(), 0L),
        clock.instant());
  }

  private Map<UUID, Long> redemptions(List<UUID> rewardIds) {
    if (rewardIds.isEmpty()) {
      return Map.of();
    }
    return rewards.redemptions(rewardIds, LedgerEntry.Type.REDEEM).stream()
        .collect(Collectors.toUnmodifiableMap(Redemptions::rewardId, Redemptions::count));
  }

  private RewardView view(LoyaltyReward reward, long redemptionCount, Instant now) {
    // The status needs no tier, so none is loaded.
    return new RewardView(
        reward.getId(),
        reward.details(),
        reward.getArchivedAt().orElse(null),
        reward.toReward(null).status(now, redemptionCount),
        redemptionCount,
        reward.getVersion());
  }

  private LoyaltyReward load(UUID id) {
    return rewards
        .findById(id)
        .orElseThrow(
            () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No reward %s".formatted(id)));
  }

  private LoyaltyReward save(LoyaltyReward reward) {
    try {
      return rewards.saveAndFlush(reward);
    } catch (DataIntegrityViolationException e) {
      throw references.unknownItem(e, ITEM_KEY);
    }
  }
}
