package dev.manish.dishpatch.location;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * What a location's one-off hours mean for modules with a weekly schedule of their own, such as
 * reservations (KAN-303): a holiday closure or shorter hours set once hold there too.
 */
public interface LocationSpecialHours {

  /**
   * The times on a date when the location's special hours and early closure leave its doors open.
   * On a date without special hours every time stays, because the weekly schedule is the caller's
   * own.
   *
   * @param locationId the location, in the current tenant
   * @param date the local date the times belong to
   * @param times the times to check
   * @return the times that stay, in the given order
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} for an unknown
   *     or archived location
   */
  List<Instant> keepOpen(UUID locationId, LocalDate date, List<Instant> times);
}
