package dev.manish.dishpatch.order;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

/** Adds up what a location sold on one day (KAN-496), such as for printing. */
public interface DaySalesReports {

  /**
   * A day's sales. The caller decides who may see them.
   *
   * @param locationId the location
   * @param day the day in the location's time zone, or empty for today
   * @param person only the orders this staff member took, or empty for every order
   * @return the sales
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} when there is
   *     no such location
   */
  DaySales of(UUID locationId, Optional<LocalDate> day, Optional<UUID> person);
}
