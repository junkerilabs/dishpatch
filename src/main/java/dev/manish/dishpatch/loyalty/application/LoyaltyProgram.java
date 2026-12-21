package dev.manish.dishpatch.loyalty.application;

import dev.manish.dishpatch.loyalty.application.ProgramReads.Program;
import dev.manish.dishpatch.loyalty.domain.Campaign;
import dev.manish.dishpatch.loyalty.domain.LoyaltyCampaign;
import dev.manish.dishpatch.loyalty.domain.LoyaltyReward;
import dev.manish.dishpatch.loyalty.domain.LoyaltySettings;
import dev.manish.dishpatch.loyalty.domain.LoyaltyTier;
import dev.manish.dishpatch.loyalty.domain.ProgramTerms;
import dev.manish.dishpatch.loyalty.domain.Reward;
import dev.manish.dishpatch.loyalty.domain.Tier;
import dev.manish.dishpatch.shared.cache.TenantKeyGenerator;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The program as anyone may see it before signing in (KAN-122): its terms, its tiers, the rewards
 * on offer and the campaigns running now. Cached per tenant (ADR 0006); every change to the
 * settings, tiers, rewards or campaigns evicts the cache, and its expiry covers a reward or
 * campaign that starts, ends or sells out on its own.
 */
@Service
public class LoyaltyProgram {

  /** The cache of public programs, one per tenant. */
  public static final String CACHE = "loyalty-programs";

  private final ProgramReads reads;

  /**
   * Creates the service.
   *
   * @param reads loads the program and its live catalog
   */
  public LoyaltyProgram(ProgramReads reads) {
    this.reads = reads;
  }

  /**
   * The program of the bound tenant. While it is off, the lists are empty.
   *
   * @return the program
   */
  @Cacheable(cacheNames = CACHE, keyGenerator = TenantKeyGenerator.NAME)
  @Transactional(readOnly = true)
  public PublicProgram get() {
    Program program = reads.program();
    LoyaltySettings settings = program.settings();
    if (!settings.isEnabled()) {
      return new PublicProgram(
          false,
          settings.getSignupBonus(),
          settings.terms(),
          settings.locationIds().stream().sorted().toList(),
          List.of(),
          List.of(),
          List.of());
    }
    List<ProgramTier> tiers =
        program.terms().tiersEnabled()
            ? program.tierRows().stream()
                .sorted(Comparator.comparingInt(LoyaltyTier::getMinPoints))
                .map(ProgramTier::from)
                .toList()
            : List.of();
    // The public program knows no member or location: only what is offered to nobody is left out.
    List<ProgramReward> rewards =
        reads.rewards(program, new ProgramReads.Standing(null, 0, null, false), null).stream()
            .filter(reward -> !reward.hidden())
            .map(reward -> ProgramReward.from(reward.details(), reward.reward(), program))
            .toList();
    List<ProgramCampaign> campaigns =
        reads.liveCampaigns(program).stream()
            .map(campaign -> ProgramCampaign.from(campaign, program))
            .toList();
    return new PublicProgram(
        true,
        settings.getSignupBonus(),
        settings.terms(),
        settings.locationIds().stream().sorted().toList(),
        tiers,
        rewards,
        campaigns);
  }

  /**
   * The program as the storefront shows it.
   *
   * @param enabled whether the program is on
   * @param signupBonus the points paid once with a member's first earning order
   * @param terms how points are earned, spent, tiered and expired
   * @param locationIds the locations it runs at; empty for every location
   * @param tiers the tiers members can reach, lowest first; empty while tiers are off
   * @param rewards the rewards on offer, in display order
   * @param campaigns the campaigns running now
   */
  public record PublicProgram(
      boolean enabled,
      int signupBonus,
      ProgramTerms terms,
      List<UUID> locationIds,
      List<ProgramTier> tiers,
      List<ProgramReward> rewards,
      List<ProgramCampaign> campaigns) {

    /** Copies the lists. */
    public PublicProgram {
      Objects.requireNonNull(terms, "terms");
      locationIds = List.copyOf(locationIds);
      tiers = List.copyOf(tiers);
      rewards = List.copyOf(rewards);
      campaigns = List.copyOf(campaigns);
    }
  }

  /**
   * A tier members can reach.
   *
   * @param id the tier
   * @param name what members see
   * @param minPoints the qualifying points that reach it
   * @param earnMultiplier what it multiplies an order's points by
   * @param benefits what members are told they get, or {@code null}
   */
  public record ProgramTier(
      UUID id, String name, int minPoints, BigDecimal earnMultiplier, String benefits) {

    static ProgramTier from(LoyaltyTier tier) {
      return new ProgramTier(
          tier.getId(),
          tier.getName(),
          tier.getMinPoints(),
          tier.getEarnMultiplier(),
          tier.getBenefits().orElse(null));
    }
  }

  /**
   * A reward on offer.
   *
   * @param id the reward
   * @param name what members see
   * @param description more for members, or {@code null}
   * @param imageUrl a picture, or {@code null}
   * @param type what it gives
   * @param pointsCost the points it costs
   * @param menuItemId for a free item, the item
   * @param amountOff for an amount off, the amount
   * @param percentOff for a percent off, the percent
   * @param maxDiscount for a percent off, the most it takes off, or {@code null}
   * @param minSubtotal the subtotal after the coupon an order needs, or {@code null}
   * @param minTierId the tier a member needs, or {@code null}
   * @param minTierName that tier's name, or {@code null}
   * @param locationIds the locations it is offered at; empty for every location
   * @param endsAt when it stops being offered, or {@code null}
   */
  public record ProgramReward(
      UUID id,
      String name,
      String description,
      String imageUrl,
      Reward.Type type,
      int pointsCost,
      UUID menuItemId,
      BigDecimal amountOff,
      Integer percentOff,
      BigDecimal maxDiscount,
      BigDecimal minSubtotal,
      UUID minTierId,
      String minTierName,
      List<UUID> locationIds,
      Instant endsAt) {

    static ProgramReward from(LoyaltyReward.Details details, Reward reward, Program program) {
      Optional<Tier> minTier = Optional.ofNullable(program.tier(details.minTierId()));
      return new ProgramReward(
          reward.id(),
          details.name(),
          details.description(),
          details.imageUrl(),
          details.type(),
          details.pointsCost(),
          details.menuItemId(),
          details.amountOff(),
          details.percentOff(),
          details.maxDiscount(),
          details.minSubtotal(),
          minTier.map(Tier::id).orElse(null),
          minTier.map(Tier::name).orElse(null),
          details.locationIds().stream().sorted().toList(),
          details.endsAt());
    }
  }

  /**
   * A campaign running now.
   *
   * @param id the campaign
   * @param name what members see
   * @param description more for members, or {@code null}
   * @param type what it gives
   * @param multiplier for a multiplier campaign, the multiplier
   * @param bonusPoints for the other types, the bonus
   * @param menuItemIds for an item bonus, the items it pays for
   * @param daysOfWeek the days it runs, in the location's time zone; empty for every day
   * @param locationIds the locations it runs at; empty for every location
   * @param endsAt when it ends, or {@code null}
   * @param minTierId the tier a member needs, or {@code null}
   * @param minTierName that tier's name, or {@code null}
   */
  public record ProgramCampaign(
      UUID id,
      String name,
      String description,
      Campaign.Type type,
      BigDecimal multiplier,
      Integer bonusPoints,
      List<UUID> menuItemIds,
      List<DayOfWeek> daysOfWeek,
      List<UUID> locationIds,
      Instant endsAt,
      UUID minTierId,
      String minTierName) {

    static ProgramCampaign from(LoyaltyCampaign campaign, Program program) {
      LoyaltyCampaign.Details details = campaign.details();
      Optional<Tier> minTier = Optional.ofNullable(program.tier(details.minTierId()));
      return new ProgramCampaign(
          campaign.getId(),
          details.name(),
          details.description(),
          details.type(),
          details.multiplier(),
          details.bonusPoints(),
          details.menuItemIds().stream().sorted().toList(),
          details.daysOfWeek().stream().sorted().toList(),
          details.locationIds().stream().sorted().toList(),
          details.endsAt(),
          minTier.map(Tier::id).orElse(null),
          minTier.map(Tier::name).orElse(null));
    }
  }
}
