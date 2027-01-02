package dev.manish.dishpatch.coupon.domain;

import dev.manish.dishpatch.coupon.DiscountOffer;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A discount that an order may get: as it is now, or as it was when the order got it.
 *
 * @param id the discount
 * @param name what guests read
 * @param offer its terms
 * @param until when it was changed or switched off, or {@code null} while it is like this
 */
public record RunningDiscount(UUID id, String name, DiscountOffer offer, @Nullable Instant until) {

  /** Whether it counts for a dish that was ordered at a time. */
  boolean runsAt(Instant at, ZoneId zone) {
    return (until == null || at.isBefore(until)) && offer.runsAt(at, zone);
  }
}
