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
 * @param dishpatchFee the Dishpatch fee the order kept when it was placed (KAN-230), sent as the
 *     application fee (KAN-222); zero when it has none
 * @param estimatedProcessingFee the processor's fee the order's snapshot estimated, which the
 *     payment compares with what the processor really charged (KAN-225); zero when none
 */
public record PayableOrder(
    UUID id,
    UUID locationId,
    String orderNumber,
    Optional<UUID> customerId,
    OrderStatus status,
    boolean payableOnline,
    boolean awaitingPayment,
    Money total,
    Money dishpatchFee,
    Money estimatedProcessingFee) {

  /**
   * Checks the values are present and the Dishpatch fee is in the total's currency, not negative,
   * and less than any total it is taken from.
   */
  public PayableOrder {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(locationId, "locationId");
    Objects.requireNonNull(orderNumber, "orderNumber");
    Objects.requireNonNull(customerId, "customerId");
    Objects.requireNonNull(status, "status");
    Objects.requireNonNull(total, "total");
    Objects.requireNonNull(dishpatchFee, "dishpatchFee");
    Objects.requireNonNull(estimatedProcessingFee, "estimatedProcessingFee");
    if (!dishpatchFee.currency().equals(total.currency()) || dishpatchFee.isNegative()) {
      throw new IllegalArgumentException("The Dishpatch fee is in the order's currency");
    }
    if (dishpatchFee.amount().signum() > 0 && !total.isGreaterThan(dishpatchFee)) {
      throw new IllegalArgumentException("The Dishpatch fee stays below the order's total");
    }
  }

  /**
   * An order with no Dishpatch fee, such as one paid in cash.
   *
   * @param id the order
   * @param locationId the order's location
   * @param orderNumber the number shown to the customer
   * @param customerId the signed-in customer, or empty for a guest
   * @param status the order's status
   * @param payableOnline true when the customer pays by card
   * @param awaitingPayment true while the payment has not arrived yet
   * @param total the amount to collect
   */
  public PayableOrder(
      UUID id,
      UUID locationId,
      String orderNumber,
      Optional<UUID> customerId,
      OrderStatus status,
      boolean payableOnline,
      boolean awaitingPayment,
      Money total) {
    this(
        id,
        locationId,
        orderNumber,
        customerId,
        status,
        payableOnline,
        awaitingPayment,
        total,
        Money.zero(total.currency()),
        Money.zero(total.currency()));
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
