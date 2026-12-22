package dev.manish.dishpatch.loyalty.application;

import dev.manish.dishpatch.loyalty.domain.LoyaltySettings;
import dev.manish.dishpatch.loyalty.domain.LoyaltyTier;
import dev.manish.dishpatch.loyalty.domain.ProgramTerms;
import dev.manish.dishpatch.loyalty.domain.Tier;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltySettingsRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyTierRepository;
import dev.manish.dishpatch.loyalty.infrastructure.MemberTiers;
import dev.manish.dishpatch.loyalty.infrastructure.MemberTiers.MemberTier;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Works out every member's tier again from their qualifying points, in batches of {@value #BATCH}
 * members, each batch in its own transaction, and records each change of the tier in force.
 *
 * <p>Runs after the tiers or the tier settings change ({@link RetierTask}), and for one member
 * after an order earns or is reversed ({@link #refreshMember}). A run is safe to repeat: a member
 * whose tier is already right is left alone. While tiers are off nothing is changed; the rules
 * ignore tiers then, and turning them on schedules a run.
 */
@Service
public class TierRefresh {

  /** Members read and updated per transaction. */
  static final int BATCH = 500;

  private static final Logger LOG = LoggerFactory.getLogger(TierRefresh.class);

  private final LoyaltySettingsRepository settings;
  private final LoyaltyTierRepository tiers;
  private final MemberTiers members;
  private final TransactionTemplate transactions;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param settings reads the program's terms
   * @param tiers reads the tiers members can reach
   * @param members reads members in batches and moves their tier
   * @param transactions runs each batch in its own transaction
   * @param clock the time of the refresh
   */
  public TierRefresh(
      LoyaltySettingsRepository settings,
      LoyaltyTierRepository tiers,
      MemberTiers members,
      TransactionTemplate transactions,
      Clock clock) {
    this.settings = settings;
    this.tiers = tiers;
    this.members = members;
    this.transactions = transactions;
    this.clock = clock;
  }

  /**
   * Refreshes every member of the current tenant.
   *
   * @return how many members' tier in force changed
   */
  public int refreshAll() {
    ProgramTerms terms =
        settings.findCurrent().map(LoyaltySettings::terms).orElse(ProgramTerms.DEFAULTS);
    if (!terms.tiersEnabled()) {
      return 0;
    }
    Instant now = clock.instant();
    Map<UUID, Tier> reachable = reachable();
    Instant since = terms.qualifyingSince(now).orElse(Instant.EPOCH);
    int changed = 0;
    UUID after = null;
    while (true) {
      UUID start = after;
      Batch batch =
          Objects.requireNonNull(
              transactions.execute(status -> {
                List<MemberTier> page = members.page(start, since, BATCH);
                List<Plan> plans =
                    page.stream()
                        .map(member -> plan(member, reachable, now))
                        .flatMap(Optional::stream)
                        .toList();
                int changes = apply(plans);
                return new Batch(
                    page.isEmpty() ? null : page.getLast().memberId(), page.size(), changes);
              }));
      changed += batch.changed();
      if (batch.size() < BATCH) {
        break;
      }
      after = batch.last();
    }
    LOG.atInfo().setMessage("Loyalty tiers refreshed").addKeyValue("items", changed).log();
    return changed;
  }

  /**
   * Refreshes one member whose qualifying points just moved, such as after an order earned or was
   * reversed, in the caller's transaction, so the points and the tier commit together.
   *
   * @param memberId the member
   * @return whether their tier in force changed
   */
  boolean refreshMember(UUID memberId) {
    ProgramTerms terms =
        settings.findCurrent().map(LoyaltySettings::terms).orElse(ProgramTerms.DEFAULTS);
    if (!terms.tiersEnabled()) {
      return false;
    }
    Instant now = clock.instant();
    return members
        .one(memberId, terms.qualifyingSince(now).orElse(Instant.EPOCH))
        .flatMap(member -> plan(member, reachable(), now))
        .map(plan -> apply(List.of(plan)) > 0)
        .orElse(false);
  }

  /**
   * Writes the plans: one statement each for the moves and the changes, so a batch holds its row
   * locks for a few round trips rather than two per member.
   *
   * @return how many tiers in force changed
   */
  private int apply(List<Plan> plans) {
    members.moveAll(
        plans.stream()
            .filter(Plan::moves)
            .map(plan -> new MemberTiers.Move(plan.memberId(), plan.reachedId()))
            .toList());
    List<MemberTiers.Change> changes =
        plans.stream().map(Plan::change).flatMap(Optional::stream).toList();
    members.recordChanges(changes);
    return changes.size();
  }

  private Map<UUID, Tier> reachable() {
    return tiers.findByArchivedAtIsNullAndActiveTrue().stream()
        .map(LoyaltyTier::toTier)
        .collect(Collectors.toUnmodifiableMap(Tier::id, Function.identity()));
  }

  /** One batch's outcome: its last member, its size and how many tiers in force changed. */
  private record Batch(UUID last, int size, int changed) {}

  /**
   * What a refresh would change for one member: the tier their points reach, and the change of the
   * tier in force to record.
   *
   * @return the plan, or empty when nothing changes
   */
  private static Optional<Plan> plan(MemberTier member, Map<UUID, Tier> reachable, Instant now) {
    int qualifying = (int) Math.min(Integer.MAX_VALUE, member.qualifyingPoints());
    Optional<Tier> reached = Tier.reachedWith(reachable.values(), qualifying);
    UUID reachedId = reached.map(Tier::id).orElse(null);
    boolean moves = !Objects.equals(reachedId, member.tierId());
    Optional<Tier> override = Optional.ofNullable(member.overrideId()).map(reachable::get);
    boolean overrideLasts =
        override.isPresent()
            && (member.overrideUntil() == null || member.overrideUntil().isAfter(now));
    UUID before = overrideLasts ? member.overrideId() : member.tierId();
    UUID after =
        Tier.inForce(reached, override, member.overrideUntil(), now).map(Tier::id).orElse(null);
    Optional<MemberTiers.Change> change =
        Objects.equals(before, after)
            ? Optional.empty()
            : Optional.of(
                new MemberTiers.Change(
                    member.memberId(), before, after, reason(before, after, reachable)));
    if (!moves && change.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(new Plan(member.memberId(), moves, reachedId, change));
  }

  /**
   * What a refresh changes for one member.
   *
   * @param memberId the member
   * @param moves whether the tier their points reach moves
   * @param reachedId the tier their points reach, or {@code null}
   * @param change the change of the tier in force to record, if any
   */
  private record Plan(
      UUID memberId, boolean moves, UUID reachedId, Optional<MemberTiers.Change> change) {}

  /**
   * Why the tier in force changed: the old tier was archived or switched off, or the member moved
   * up or down. One row per change, unlike legacy, which wrote two when a tier was deleted.
   */
  private static String reason(UUID before, UUID after, Map<UUID, Tier> reachable) {
    if (before != null && !reachable.containsKey(before)) {
      return "TIER_REMOVED";
    }
    if (after == null) {
      return "DOWNGRADED";
    }
    if (before == null) {
      return "QUALIFIED";
    }
    return reachable.get(after).minPoints() > reachable.get(before).minPoints()
        ? "QUALIFIED"
        : "DOWNGRADED";
  }
}
