package dev.manish.dishpatch.order;

import dev.manish.dishpatch.shared.Money;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * What the payment module needs to know to collect an order's total (KAN-111). The amount is always
 * the order's stored total, never one a client sends.
 *
 * @param id the order
 * @param locationId the order's location, whose payment account collects the money
 * @param orderNumber the number shown to the customer
 * @param customerId the signed-in customer who placed it, or empty for a guest
 * @param status the order's status
 * @param payableOnline true when the customer pays by card, false for cash
 * @param awaitingPayment true while the payment has not arrived yet, also after a failed attempt
 * @param total the amount to collect
 */
public record PayableOrder(
    UUID id,
    UUID locationId,
    String orderNumber,
    Optional<UUID> customerId,
    OrderStatus status,
    boolean payableOnline,
    boolean awaitingPayment,
    Money total) {

  /** Checks the values are present. */
  public PayableOrder {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(locationId, "locationId");
    Objects.requireNonNull(orderNumber, "orderNumber");
    Objects.requireNonNull(customerId, "customerId");
    Objects.requireNonNull(status, "status");
    Objects.requireNonNull(total, "total");
  }

  /**
   * Whether the order was cancelled, so it takes no payment and a payment that still arrives is
   * refunded.
   *
   * @return true when it is cancelled
   */
  public boolean isCancelled() {
    return status == OrderStatus.CANCELLED;
  }

  /**
   * Whether the signed-in user placed this order.
   *
   * @param userId the signed-in user
   * @return true when it is their order
   */
  public boolean placedBy(UUID userId) {
    return customerId.filter(userId::equals).isPresent();
  }
}
