package dev.manish.dishpatch.loyalty.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Optional;

/**
 * The order's own points: {@code floor(paid x pointsPerDollar)}, then {@code floor(that x tier
 * multiplier)}. The paid amount excludes tax, tip and fees; with no tier in force the multiplier is
 * 1.
 */
final class BaseEarn implements EarnRule {

  private static final String ORDER_POINTS = "Order points";

  @Override
  public List<EarnBreakdown.Row> award(EarnRules.Input input, EarnBreakdown soFar) {
    int base = floor(input.order().paidAmount().amount().multiply(input.terms().pointsPerDollar()));
    Optional<Tier> tier = input.tierInForce();
    BigDecimal multiplier = tier.map(Tier::earnMultiplier).orElse(BigDecimal.ONE);
    int points = floor(BigDecimal.valueOf(base).multiply(multiplier));
    if (points < 1) {
      return List.of();
    }
    String label =
        tier.filter(t -> multiplier.compareTo(BigDecimal.ONE) > 0)
            .map(t -> "%s %sx".formatted(t.name(), multiplier.stripTrailingZeros().toPlainString()))
            .orElse(ORDER_POINTS);
    return List.of(new EarnBreakdown.Row(EarnBreakdown.Kind.EARN, points, null, label));
  }

  /** Rounds points down to a whole number. */
  static int floor(BigDecimal points) {
    return points.setScale(0, RoundingMode.FLOOR).intValueExact();
  }
}
