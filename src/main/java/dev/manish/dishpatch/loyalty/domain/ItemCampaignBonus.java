package dev.manish.dishpatch.loyalty.domain;

import java.util.Comparator;
import java.util.List;

/**
 * Every item bonus campaign that applies adds its bonus for each unit of its items in the order.
 * Rows come in campaign id order; a campaign none of whose items is in the order adds nothing.
 */
final class ItemCampaignBonus implements EarnRule {

  @Override
  public List<EarnBreakdown.Row> award(EarnRules.Input input, EarnBreakdown soFar) {
    return input
        .live(Campaign.Type.ITEM_BONUS)
        .filter(campaign -> input.order().quantityOf(campaign.menuItemIds()) > 0)
        .sorted(Comparator.comparing(Campaign::id))
        .map(campaign ->
            new EarnBreakdown.Row(
                EarnBreakdown.Kind.CAMPAIGN_BONUS,
                Math.multiplyExact(
                    campaign.bonusPoints(), input.order().quantityOf(campaign.menuItemIds())),
                campaign.id(),
                campaign.name()))
        .toList();
  }
}
