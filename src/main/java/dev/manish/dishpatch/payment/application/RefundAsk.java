package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.payment.domain.RefundKind;
import dev.manish.dishpatch.pricing.RefundPricing;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/**
 * What staff ask to refund.
 *
 * @param kind a full, amount or item refund
 * @param amount the amount, for an amount refund; {@code null} otherwise
 * @param items the units per order line, for an item refund; empty otherwise
 */
public record RefundAsk(RefundKind kind, BigDecimal amount, List<RefundPricing.Selection> items) {

  /** Checks the kind is present and copies the items. */
  public RefundAsk {
    Objects.requireNonNull(kind, "kind");
    items = items == null ? List.of() : List.copyOf(items);
  }
}
