package dev.manish.dishpatch.loyalty.domain;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * The loyalty rules engine: what an order earns, and why. The only place points are worked out, so
 * a checkout quote, the saved order and its credit always agree. Pure: the caller loads the
 * program, the member's tier and the campaigns.
 *
 * <p>The rules run in this order, each a small class:
 *
 * <ol>
 *   <li>{@link BaseEarn}: {@code floor(paid x pointsPerDollar)}, then {@code floor(x tier
 *       multiplier)};
 *   <li>{@link MultiplierCampaignBonus}: the best multiplier campaign adds {@code floor(points x m)
 *       - points};
 *   <li>{@link ItemCampaignBonus}: each item campaign adds its bonus per unit of its items;
 *   <li>{@link FirstOrderCampaignBonus}: the biggest first-order bonus, on the member's first
 *       order.
 * </ol>
 *
 * <p>Rounding: every step rounds down to a whole point, so a member never gets a fraction of a
 * point and the rows always add up to the total. The paid amount is the subtotal after the coupon
 * less the loyalty discount, never below zero; tax, tip and fees never earn points. An order a
 * coupon or reward paid for in full earns nothing, campaign bonuses included (KAN-280).
 */
public final class EarnRules {

  private static final List<EarnRule> RULES =
      List.of(
          new BaseEarn(),
          new MultiplierCampaignBonus(),
          new ItemCampaignBonus(),
          new FirstOrderCampaignBonus());

  private EarnRules() {}

  /**
   * Works out what an order earns.
   *
   * @param input the order, the program, the member's tier and the campaigns
   * @return the breakdown; {@link EarnBreakdown#NONE} when the order earns nothing
   */
  public static EarnBreakdown calculate(Input input) {
    EarnBreakdown breakdown = EarnBreakdown.NONE;
    if (input.order().paidAmount().amount().signum() == 0) {
      return breakdown;
    }
    for (EarnRule rule : RULES) {
      breakdown = breakdown.plus(rule.award(input, breakdown));
    }
    return breakdown;
  }

  /**
   * What the rules read.
   *
   * @param order the order
   * @param terms the program's terms
   * @param memberTier the member's tier in force; empty for a guest or a member with no tier
   * @param campaigns the program's campaigns; the rules keep those that apply to the order
   * @param firstOrder whether this is the member's first order; always false for a guest
   */
  public record Input(
      OrderSnapshot order,
      ProgramTerms terms,
      Optional<Tier> memberTier,
      List<Campaign> campaigns,
      boolean firstOrder) {

    /** Checks the input and copies the campaigns. */
    public Input {
      Objects.requireNonNull(order, "order");
      Objects.requireNonNull(terms, "terms");
      Objects.requireNonNull(memberTier, "memberTier");
      campaigns = List.copyOf(campaigns);
    }

    /**
     * The member's tier when tiers apply.
     *
     * @return the tier, or empty when tiers are off or the member has none
     */
    Optional<Tier> tierInForce() {
      return terms.tiersEnabled() ? memberTier : Optional.empty();
    }

    /**
     * The campaigns of a type that apply to the order.
     *
     * @param type the type
     * @return the campaigns
     */
    Stream<Campaign> live(Campaign.Type type) {
      return campaigns.stream()
          .filter(campaign -> campaign.type() == type)
          .filter(campaign -> campaign.appliesTo(order, tierInForce(), terms.tiersEnabled()));
    }
  }
}
