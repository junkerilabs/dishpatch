package dev.manish.dishpatch.order;

import java.util.Objects;
import java.util.UUID;

/**
 * Published while staff cancel an order that the guest had already got, inside the transaction that
 * cancels it. What the guest paid online goes back after it, so a listener may refuse the
 * cancellation by throwing.
 *
 * @param orderId the order
 * @param decidedBy the manager or owner who cancels it, or who approved that a staff member does
 */
public record OrderCancelledLate(UUID orderId, UUID decidedBy) {

  /** Checks the parts are present. */
  public OrderCancelledLate {
    Objects.requireNonNull(orderId, "orderId");
    Objects.requireNonNull(decidedBy, "decidedBy");
  }
}
