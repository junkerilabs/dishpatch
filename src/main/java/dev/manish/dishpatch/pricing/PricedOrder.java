package dev.manish.dishpatch.pricing;

import java.util.List;
import java.util.Objects;

/**
 * The calculator's result: the order's money parts and each line, in the order they were given.
 *
 * @param breakdown the order's money parts
 * @param lines the priced lines
 */
public record PricedOrder(PriceBreakdown breakdown, List<PricedLine> lines) {

  /** Checks the parts and copies the lines. */
  public PricedOrder {
    Objects.requireNonNull(breakdown, "breakdown");
    lines = List.copyOf(lines);
  }
}
