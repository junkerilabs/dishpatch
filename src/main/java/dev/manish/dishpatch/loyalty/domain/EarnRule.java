package dev.manish.dishpatch.loyalty.domain;

import java.util.List;

/**
 * One rule that adds rows to an order's {@link EarnBreakdown}. {@link EarnRules} runs every rule in
 * turn, each seeing the rows the earlier ones gave. Rules are pure and round points down.
 */
sealed interface EarnRule
    permits BaseEarn, MultiplierCampaignBonus, ItemCampaignBonus, FirstOrderCampaignBonus {

  /**
   * The rows this rule adds.
   *
   * @param input the order, the program, the member's tier and the campaigns
   * @param soFar the rows the earlier rules gave
   * @return the rows to add, each with at least one point; empty for none
   */
  List<EarnBreakdown.Row> award(EarnRules.Input input, EarnBreakdown soFar);
}
