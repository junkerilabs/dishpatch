package dev.manish.dishpatch.order;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Publish inside the transaction that changed where an order's delivery stands, such as a courier
 * picking it up (KAN-150). Open order screens then hear of it once the transaction commits
 * (KAN-107).
 *
 * @param orderId the order
 * @param locationId the location that makes it
 * @param deliveryStatus the delivery's new status, in upper snake case
 * @param changedAt when it changed
 */
public record OrderDeliveryChanged(
    UUID orderId, UUID locationId, String deliveryStatus, Instant changedAt) {

  private static final Pattern STATUS = Pattern.compile("[A-Z][A-Z_]{0,39}");

  /** Checks the parts; the status is shown to customers, so only a status name gets through. */
  public OrderDeliveryChanged {
    Objects.requireNonNull(orderId, "orderId");
    Objects.requireNonNull(locationId, "locationId");
    Objects.requireNonNull(changedAt, "changedAt");
    if (!STATUS.matcher(deliveryStatus).matches()) {
      throw new IllegalArgumentException("A delivery status is an upper snake case name");
    }
  }
}
