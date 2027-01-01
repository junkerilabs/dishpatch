package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.payment.domain.RefundKind;
import dev.manish.dishpatch.pricing.RefundPricing;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * What staff ask to refund.
 *
 * @param kind a full, amount or item refund
 * @param amount the amount, for an amount refund; {@code null} otherwise
 * @param items the units per order line, for an item refund; empty otherwise
 * @param paymentId the payment that it goes back on, when the order was paid in several ways; a
 *     full refund then gives back what is left of that payment. {@code null} for whichever fits
 */
public record RefundAsk(
    RefundKind kind,
    BigDecimal amount,
    List<RefundPricing.Selection> items,
    @Nullable UUID paymentId) {

  /** A refund of an order that was paid one way. */
  public RefundAsk(RefundKind kind, BigDecimal amount, List<RefundPricing.Selection> items) {
    this(kind, amount, items, null);
  }

  /** Checks the kind is present and copies the items. */
  public RefundAsk {
    Objects.requireNonNull(kind, "kind");
    items = items == null ? List.of() : List.copyOf(items);
  }
}
