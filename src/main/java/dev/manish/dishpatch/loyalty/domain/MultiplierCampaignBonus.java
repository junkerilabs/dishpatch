package dev.manish.dishpatch.loyalty.domain;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;

/**
 * The best multiplier campaign that applies, and only that one: it adds {@code floor(orderPoints x
 * multiplier) - orderPoints}, so it multiplies the points after the tier multiplier. Of two equal
 * multipliers the campaign with the smaller id wins, so the result never depends on load order.
 */
final class MultiplierCampaignBonus implements EarnRule {

  @Override
  public List<EarnBreakdown.Row> award(EarnRules.Input input, EarnBreakdown soFar) {
    int orderPoints = soFar.orderPoints();
    return input
        .live(Campaign.Type.MULTIPLIER)
        .max(
            Comparator.comparing(Campaign::multiplier)
                .thenComparing(Campaign::id, Comparator.reverseOrder()))
        .map(campaign -> {
          int extra =
              BaseEarn.floor(BigDecimal.valueOf(orderPoints).multiply(campaign.multiplier()))
                  - orderPoints;
          return extra < 1
              ? List.<EarnBreakdown.Row>of()
              : List.of(
                  new EarnBreakdown.Row(
                      EarnBreakdown.Kind.CAMPAIGN_BONUS, extra, campaign.id(), campaign.name()));
        })
        .orElse(List.of());
  }
}
