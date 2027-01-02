package dev.manish.dishpatch.delivery.domain;

import dev.manish.dishpatch.order.DeliveryStatus;
import java.time.Instant;
import java.util.Optional;

/**
 * A delivery as its provider reports it.
 *
 * @param status where it stands; empty for a quote, or a status this code does not know
 * @param fee what the provider charges the restaurant, in the smallest unit of its currency
 * @param tip the driver's tip it passes on, in the same unit
 * @param trackingUrl where the customer follows the driver
 * @param supportReference what to quote to the provider's support
 * @param pickupAt when the driver is expected at the restaurant
 * @param dropoffAt when the order is expected at the customer's
 * @param cancellationReason why it was cancelled
 */
public record DeliveryReport(
    Optional<DeliveryStatus> status,
    Optional<Long> fee,
    Optional<Long> tip,
    Optional<String> trackingUrl,
    Optional<String> supportReference,
    Optional<Instant> pickupAt,
    Optional<Instant> dropoffAt,
    Optional<String> cancellationReason) {}
