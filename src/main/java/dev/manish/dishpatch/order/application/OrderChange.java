package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.pricing.OrderChannel;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One change to an order, as open order screens hear of it (KAN-107). It says what changed and not
 * the order itself, so it carries no personal data; the screen reads the order again for the rest.
 *
 * @param orderId the order
 * @param locationId the location that makes it
 * @param type what changed
 * @param status the order's status after the change, when the change says it
 * @param channel where the order was placed, when the change says it
 * @param deliveryStatus where the delivery stands, for {@link Type#DELIVERY}
 * @param at when it changed
 * @param awaitsPayment with {@link Type#PLACED} and {@link Type#MISSED}, whether its card payment
 *     has not arrived yet
 */
public record OrderChange(
    UUID orderId,
    UUID locationId,
    Type type,
    Optional<OrderStatus> status,
    Optional<OrderChannel> channel,
    Optional<String> deliveryStatus,
    Instant at,
    Boolean awaitsPayment)
    implements LiveChange {

  /** Checks the parts are present. */
  public OrderChange {
    Objects.requireNonNull(orderId, "orderId");
    Objects.requireNonNull(locationId, "locationId");
    Objects.requireNonNull(type, "type");
    Objects.requireNonNull(status, "status");
    Objects.requireNonNull(channel, "channel");
    Objects.requireNonNull(deliveryStatus, "deliveryStatus");
    Objects.requireNonNull(at, "at");
    // An instance that is a version behind says nothing of it.
    awaitsPayment = Boolean.TRUE.equals(awaitsPayment);
  }

  /**
   * A change that says nothing about a payment that is awaited.
   *
   * @param orderId the order
   * @param locationId the location that makes it
   * @param type what changed
   * @param status the order's status after the change, when the change says it
   * @param channel where the order was placed, when the change says it
   * @param deliveryStatus where the delivery stands, for {@link Type#DELIVERY}
   * @param at when it changed
   */
  public OrderChange(
      UUID orderId,
      UUID locationId,
      Type type,
      Optional<OrderStatus> status,
      Optional<OrderChannel> channel,
      Optional<String> deliveryStatus,
      Instant at) {
    this(orderId, locationId, type, status, channel, deliveryStatus, at, false);
  }

  /** What changed on the order. */
  public enum Type {
    /** The order was placed. */
    PLACED,
    /** The order moved to another status. */
    STATUS,
    /** The order's payment arrived, or money was given back. */
    PAYMENT,
    /** An order for a later time moved to another time. */
    TIME,
    /** The order's delivery moved on. */
    DELIVERY,
    /** The kitchen marked a line, or bumped or recalled the order (KAN-370). */
    KITCHEN,
    /** Something above changed while the screen was disconnected. */
    MISSED
  }
}
