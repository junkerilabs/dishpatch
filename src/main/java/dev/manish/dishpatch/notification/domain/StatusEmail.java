package dev.manish.dishpatch.notification.domain;

import dev.manish.dishpatch.order.OrderStatus;
import java.util.Optional;

/** The order status changes customers can be emailed about (KAN-106). */
public enum StatusEmail {
  /** The order was accepted, by staff or automatically. */
  CONFIRMED,
  /** The order is ready to pick up, or ready to hand to the driver. */
  READY,
  /** The order left for delivery. */
  OUT_FOR_DELIVERY,
  /** The order was cancelled. */
  CANCELLED;

  /**
   * The email for a status, if there is one.
   *
   * @param status the status the order moved to
   * @return the email, or empty for a status customers are not emailed about
   */
  public static Optional<StatusEmail> of(OrderStatus status) {
    return switch (status) {
      case CONFIRMED -> Optional.of(CONFIRMED);
      case READY_FOR_PICKUP -> Optional.of(READY);
      case OUT_FOR_DELIVERY -> Optional.of(OUT_FOR_DELIVERY);
      case CANCELLED -> Optional.of(CANCELLED);
      case PENDING, PREPARING, READY, PICKED_UP, DELIVERED, SERVED -> Optional.empty();
    };
  }

  /**
   * Whether a customer may turn this email off. A cancellation changes what they pay, so it is not
   * optional.
   *
   * @return true for an optional update
   */
  public boolean optional() {
    return this != CANCELLED;
  }
}
