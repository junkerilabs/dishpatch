package dev.manish.dishpatch.loyalty.domain;

import java.util.Comparator;
import java.util.List;

/**
 * On the member's first order, the first-order campaign with the biggest bonus that applies, and
 * only that one. Of two equal bonuses the campaign with the smaller id wins. Guests never get it.
 */
final class FirstOrderCampaignBonus implements EarnRule {

  @Override
  public List<EarnBreakdown.Row> award(EarnRules.Input input, EarnBreakdown soFar) {
    if (!input.firstOrder()) {
      return List.of();
    }
    return input
        .live(Campaign.Type.FIRST_ORDER)
        .max(
            Comparator.comparing(Campaign::bonusPoints)
                .thenComparing(Campaign::id, Comparator.reverseOrder()))
        .map(campaign ->
            List.of(
                new EarnBreakdown.Row(
                    EarnBreakdown.Kind.CAMPAIGN_BONUS,
                    campaign.bonusPoints(),
                    campaign.id(),
                    campaign.name())))
        .orElse(List.of());
  }
}
