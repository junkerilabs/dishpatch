package dev.manish.dishpatch.order;

import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * An order's delivery by a provider's driver, as the order shows it (KAN-150).
 *
 * @param status where it stands
 * @param trackingUrl the page where the customer follows the driver
 * @param pickupAt when the driver is expected at the restaurant
 * @param dropoffAt when the order is expected at the customer's
 * @param supportReference what staff quote to the provider's support; not for customers
 * @param problem what staff have to know or do about it; not for customers
 * @param fee what the provider charges the restaurant, without the tip; not for customers
 * @param tip the driver's tip, charged on top of the fee; not for customers
 */
public record OrderDelivery(
    DeliveryStatus status,
    Optional<String> trackingUrl,
    Optional<Instant> pickupAt,
    Optional<Instant> dropoffAt,
    Optional<String> supportReference,
    Optional<String> problem,
    Optional<Money> fee,
    Optional<Money> tip) {

  /** Checks the parts are present. */
  public OrderDelivery {
    Objects.requireNonNull(status, "status");
    Objects.requireNonNull(trackingUrl, "trackingUrl");
    Objects.requireNonNull(pickupAt, "pickupAt");
    Objects.requireNonNull(dropoffAt, "dropoffAt");
    Objects.requireNonNull(supportReference, "supportReference");
    Objects.requireNonNull(problem, "problem");
    Objects.requireNonNull(fee, "fee");
    Objects.requireNonNull(tip, "tip");
  }
}
