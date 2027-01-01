package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.Location;
import java.time.Instant;
import java.util.Optional;

/**
 * Whether staff stopped a location's online orders, whatever its hours (KAN-497).
 *
 * @param paused whether the website takes no orders because staff said so
 * @param until when it takes them again by itself, or empty when staff have to start them
 */
public record OnlineOrders(boolean paused, Optional<Instant> until) {

  static OnlineOrders of(Location location, Instant now) {
    Optional<Instant> until = location.getClosedUntil().filter(end -> end.isAfter(now));
    return location.isAcceptingOrders()
        ? new OnlineOrders(until.isPresent(), until)
        : new OnlineOrders(true, Optional.empty());
  }
}
