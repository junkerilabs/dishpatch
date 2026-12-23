package dev.manish.dishpatch.loyalty.application;

import dev.manish.dishpatch.loyalty.domain.Campaign;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.LoyaltyCampaign;
import dev.manish.dishpatch.loyalty.domain.LoyaltyMember;
import dev.manish.dishpatch.loyalty.domain.LoyaltyReward;
import dev.manish.dishpatch.loyalty.domain.LoyaltySettings;
import dev.manish.dishpatch.loyalty.domain.LoyaltyTier;
import dev.manish.dishpatch.loyalty.domain.ProgramTerms;
import dev.manish.dishpatch.loyalty.domain.Reward;
import dev.manish.dishpatch.loyalty.domain.Tier;
import dev.manish.dishpatch.loyalty.infrastructure.LedgerEntryRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyCampaignRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyMemberRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyRewardRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyRewardRepository.Redemptions;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltySettingsRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyTierRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;

/**
 * Loads the program, a customer's standing in it and the live catalog as the rules see them, for
 * the public program, checkout quotes and member self-service, so all three agree. Reads only:
 * nothing here makes a member or moves points. Callers run it inside their own read-only
 * transaction.
 *
 * <p>A member's tier is worked out from their qualifying points now, not read from the tier the
 * last refresh stored, so a member who just earned sees the tier those points reach.
 */
@Component
class ProgramReads {

  /** The most live rewards or campaigns read at once; a program has far fewer. */
  static final int CATALOG_LIMIT = 100;

  private static final Set<LedgerEntry.Type> QUALIFYING =
      Arrays.stream(LedgerEntry.Type.values())
          .filter(LedgerEntry.Type::isQualifying)
          .collect(Collectors.toCollection(() -> EnumSet.noneOf(LedgerEntry.Type.class)));

  private final LoyaltySettingsRepository settings;
  private final LoyaltyTierRepository tiers;
  private final LoyaltyMemberRepository members;
  private final LedgerEntryRepository entries;
  private final LoyaltyRewardRepository rewards;
  private final LoyaltyCampaignRepository campaigns;
  private final Clock clock;

  /**
   * Creates the reader.
   *
   * @param settings reads the program's settings
   * @param tiers reads the tiers members can reach
   * @param members reads members
   * @param entries sums qualifying points
   * @param rewards reads live rewards and counts redemptions
   * @param campaigns reads live campaigns
   * @param clock the time the program is read at
   */
  ProgramReads(
      LoyaltySettingsRepository settings,
      LoyaltyTierRepository tiers,
      LoyaltyMemberRepository members,
      LedgerEntryRepository entries,
      LoyaltyRewardRepository rewards,
      LoyaltyCampaignRepository campaigns,
      Clock clock) {
    this.settings = settings;
    this.tiers = tiers;
    this.members = members;
    this.entries = entries;
    this.rewards = rewards;
    this.campaigns = campaigns;
    this.clock = clock;
  }

  /**
   * The program now: its settings, or the defaults (off) before an owner first saves them, and the
   * tiers members can reach.
   *
   * @return the program
   */
  Program program() {
    LoyaltySettings saved = settings.findCurrent().orElseGet(LoyaltySettings::defaults);
    return Program.of(saved, tiers.findByArchivedAtIsNullAndActiveTrue(), clock.instant());
  }

  /**
   * A customer's standing: their member row, balance, qualifying points and tier in force.
   *
   * @param program the program
   * @param userId the signed-in customer, or {@code null} for a guest
   * @return the standing; a guest or a customer who never earned has no member row and no points
   */
  Standing standing(Program program, UUID userId) {
    if (userId == null) {
      return new Standing(null, 0, null, false);
    }
    LoyaltyMember member = members.findByUserId(userId).orElse(null);
    if (member == null) {
      return new Standing(null, 0, program.tierInForce(Optional.empty(), 0, null), false);
    }
    long sum =
        entries.sumSince(
            member.getId(),
            QUALIFYING,
            program.terms().qualifyingSince(program.now()).orElse(Instant.EPOCH));
    int qualifying = Math.clamp(sum, 0, Integer.MAX_VALUE);
    Optional<Tier> override = member.getTierOverrideId().map(program::tier);
    Tier inForce =
        program.tierInForce(override, qualifying, member.getTierOverrideUntil().orElse(null));
    boolean overridden = inForce != null && override.filter(inForce::equals).isPresent();
    return new Standing(member, qualifying, inForce, overridden);
  }

  /**
   * The live rewards, each with the first reason the customer may not buy it now. Redemptions given
   * back are not counted.
   *
   * @param program the program
   * @param standing the customer's standing
   * @param locationId the location they order from, or {@code null} when unknown, in which case a
   *     reward offered at some locations only is listed rather than hidden
   * @return the rewards in display order, hidden ones included
   */
  List<RewardStanding> rewards(Program program, Standing standing, UUID locationId) {
    List<LoyaltyReward> live = rewards.findLive(program.now(), Limit.of(CATALOG_LIMIT));
    if (live.isEmpty()) {
      return List.of();
    }
    List<UUID> ids = live.stream().map(LoyaltyReward::getId).toList();
    Map<UUID, Long> all = counts(rewards.redemptions(ids, LedgerEntry.Type.REDEEM));
    Map<UUID, Long> mine =
        standing.member() == null
            ? Map.of()
            : counts(
                rewards.memberRedemptions(standing.member().getId(), ids, LedgerEntry.Type.REDEEM));
    boolean tiersEnabled = program.terms().tiersEnabled();
    return live.stream()
        .map(row -> {
          LoyaltyReward.Details details = row.details();
          Reward reward = row.toReward(program.minimumTier(details.minTierId()));
          Reward.Check check =
              new Reward.Check(
                  program.now(),
                  Optional.ofNullable(locationId),
                  count(all, row.getId()),
                  count(mine, row.getId()),
                  standing.balance(),
                  Optional.ofNullable(standing.tier()),
                  tiersEnabled);
          return new RewardStanding(details, reward, reward.refusal(check).orElse(null));
        })
        .toList();
  }

  /**
   * The campaigns running now, as the rules see them.
   *
   * @param program the program
   * @return the campaigns
   */
  List<Campaign> campaigns(Program program) {
    return liveCampaigns(program).stream()
        .map(row -> row.toCampaign(program.minimumTier(row.details().minTierId())))
        .toList();
  }

  /**
   * The campaign rows running now, for the public program.
   *
   * @param program the program
   * @return the rows, by name
   */
  List<LoyaltyCampaign> liveCampaigns(Program program) {
    return campaigns.findLive(program.now(), Limit.of(CATALOG_LIMIT));
  }

  private static Map<UUID, Long> counts(Collection<Redemptions> rows) {
    return rows.stream()
        .collect(Collectors.toUnmodifiableMap(Redemptions::rewardId, Redemptions::count));
  }

  private static int count(Map<UUID, Long> counts, UUID rewardId) {
    return (int) Math.min(counts.getOrDefault(rewardId, 0L), Integer.MAX_VALUE);
  }

  /**
   * The program as read at one moment.
   *
   * @param settings its settings, possibly the unsaved defaults
   * @param tierRows the tiers members can reach, switched on and not archived
   * @param tiers the same tiers as the rules see them, by id
   * @param now the moment
   */
  record Program(
      LoyaltySettings settings, List<LoyaltyTier> tierRows, Map<UUID, Tier> tiers, Instant now) {

    static Program of(LoyaltySettings settings, List<LoyaltyTier> rows, Instant now) {
      return new Program(
          settings,
          List.copyOf(rows),
          rows.stream()
              .map(LoyaltyTier::toTier)
              .collect(Collectors.toUnmodifiableMap(Tier::id, Function.identity())),
          now);
    }

    ProgramTerms terms() {
      return settings.terms();
    }

    /**
     * A tier members can reach.
     *
     * @param id the tier, or {@code null}
     * @return the tier, or {@code null} when there is no id or the tier is switched off or
     *     archived; minimum-tier gates use {@link #minimumTier} instead, which fails closed
     */
    Tier tier(UUID id) {
      return id == null ? null : tiers.get(id);
    }

    /**
     * The minimum tier a reward or campaign names, as the rules see it. A named tier that is
     * switched off or archived is not in {@link #tiers}; it comes back as an inactive tier nobody
     * meets (KAN-263), never as no minimum, so the gate stays shut until staff reassign it.
     *
     * @param id the named tier, or {@code null} for none
     * @return the tier, an inactive stand-in for an unavailable one, or {@code null} for none
     */
    Tier minimumTier(UUID id) {
      if (id == null) {
        return null;
      }
      Tier tier = tiers.get(id);
      return tier != null
          ? tier
          : new Tier(id, "", Integer.MAX_VALUE, java.math.BigDecimal.ONE, false);
    }

    /** The tier in force: none while tiers are off; otherwise as {@link Tier#inForce} says. */
    private Tier tierInForce(Optional<Tier> override, int qualifying, Instant until) {
      if (!terms().tiersEnabled()) {
        return null;
      }
      return Tier.inForce(Tier.reachedWith(tiers.values(), qualifying), override, until, now)
          .orElse(null);
    }
  }

  /**
   * A customer's standing in the program.
   *
   * @param member their member row, or {@code null} for a guest or a customer who never earned
   * @param qualifyingPoints their qualifying points in the tier window, zero or more
   * @param tier their tier in force, or {@code null} for none or while tiers are off
   * @param overridden whether that tier is one staff set, rather than one their points reach
   */
  record Standing(LoyaltyMember member, int qualifyingPoints, Tier tier, boolean overridden) {

    int balance() {
      return member == null ? 0 : member.getBalance();
    }

    boolean left() {
      return member != null && member.hasLeft();
    }
  }

  /**
   * A live reward and whether the customer may buy it now.
   *
   * @param details what it is
   * @param reward the reward as the rules see it
   * @param refusal the first reason they may not, or {@code null} when they may
   */
  record RewardStanding(LoyaltyReward.Details details, Reward reward, Reward.Refusal refusal) {

    boolean hidden() {
      return refusal != null && refusal.hidden();
    }
  }
}
