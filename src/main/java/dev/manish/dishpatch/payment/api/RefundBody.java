package dev.manish.dishpatch.payment.api;

import dev.manish.dishpatch.payment.application.RefundAsk;
import dev.manish.dishpatch.payment.domain.RefundKind;
import dev.manish.dishpatch.pricing.RefundPricing;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * What to refund, for a quote or a request.
 *
 * @param kind a full, amount or item refund
 * @param amount the amount, for an amount refund
 * @param items the units per order line, for an item refund
 * @param reason why, kept with the refund; needed to ask for one, ignored by a quote
 * @param paymentId the payment that it goes back on, for an order paid in several ways at a till
 */
public record RefundBody(
    @NotNull RefundKind kind,
    @Schema(description = "For an amount refund: a positive amount in whole cents")
        BigDecimal amount,
    @Schema(description = ITEMS) @Size(max = 200) List<@Valid Item> items,
    @Schema(description = REASON) @Size(max = 500) String reason,
    @Schema(description = PAYMENT) UUID paymentId) {

  private static final String ITEMS = "For an item refund: the units per order line";
  private static final String REASON = "Why the money goes back; needed to ask for a refund";
  private static final String PAYMENT =
      "For an order paid in several ways at a till: the payment that it goes back on, which"
          + " tenders names. A FULL refund then gives back what is left of that payment. Left out,"
          + " it goes back on one that was made the same way and has enough left";

  RefundAsk ask() {
    return new RefundAsk(
        kind,
        amount,
        items == null
            ? List.of()
            : items.stream()
                .map(item -> new RefundPricing.Selection(item.lineId(), item.units()))
                .toList(),
        paymentId);
  }

  /**
   * Units of one order line.
   *
   * @param lineId the order line
   * @param units how many units go back
   */
  public record Item(@NotNull UUID lineId, @Positive int units) {}
}
