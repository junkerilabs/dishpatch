package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.FeeSchedules.FeeTier;
import dev.manish.dishpatch.pricing.ProcessingFee;
import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Collectors;

/** Fees as an audit event's detail names them (KAN-163). */
final class FeeText {

  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

  private FeeText() {}

  /**
   * A location's fee table, such as {@code 0.50 from 0.00, 1.00 from 25.00 USD}.
   *
   * @param table the tiers, lowest threshold first; empty while the platform's own fees apply
   * @return the text
   */
  static String table(List<FeeTier> table) {
    if (table.isEmpty()) {
      return "the platform's fee";
    }
    String tiers =
        table.stream()
            .map(tier ->
                "%s from %s"
                    .formatted(
                        tier.dishpatchFee().amount().toPlainString(),
                        tier.foodSubtotalFrom().amount().toPlainString()))
            .collect(Collectors.joining(", "));
    return "%s %s".formatted(tiers, table.getFirst().dishpatchFee().currency());
  }

  /**
   * A processing fee, such as {@code 2.9% + 0.30 USD}.
   *
   * @param fee the rate and fixed fee
   * @return the text
   */
  static String processing(ProcessingFee fee) {
    return "%s%% + %s %s"
        .formatted(
            fee.rate().multiply(HUNDRED).stripTrailingZeros().toPlainString(),
            fee.fixedFee().amount().toPlainString(),
            fee.fixedFee().currency());
  }
}
