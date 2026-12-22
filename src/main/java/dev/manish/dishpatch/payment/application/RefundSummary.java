package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.shared.Money;
import java.util.List;

/**
 * An order's refunds.
 *
 * @param total what the customer paid
 * @param refunded what the provider has given back
 * @param pending what is asked for and not settled yet
 * @param remaining what is left to refund
 * @param refunds every refund, oldest first
 */
public record RefundSummary(
    Money total, Money refunded, Money pending, Money remaining, List<RefundView> refunds) {

  /** Copies the refunds. */
  public RefundSummary {
    refunds = List.copyOf(refunds);
  }
}
