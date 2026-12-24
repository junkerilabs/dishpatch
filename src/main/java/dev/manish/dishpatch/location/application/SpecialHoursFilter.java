package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.LocationSpecialHours;
import dev.manish.dishpatch.location.domain.BusinessHours;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.SpecialHours;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.location.infrastructure.SpecialHoursRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Applies a location's special hours and early closure to other modules' times (KAN-303). */
@Service
public class SpecialHoursFilter implements LocationSpecialHours {

  private final LocationRepository locations;
  private final SpecialHoursRepository specialHours;

  /**
   * Creates the service.
   *
   * @param locations the location table
   * @param specialHours the special hours table
   */
  SpecialHoursFilter(LocationRepository locations, SpecialHoursRepository specialHours) {
    this.locations = locations;
    this.specialHours = specialHours;
  }

  @Override
  @Transactional(readOnly = true)
  public List<Instant> keepOpen(UUID locationId, LocalDate date, List<Instant> times) {
    Location location =
        locations
            .findById(locationId)
            .orElseThrow(() ->
                new DomainException(
                    PlatformErrorCode.NOT_FOUND, "No location %s".formatted(locationId)));
    Instant closedUntil = location.getClosedUntil().orElse(BusinessHours.NOT_CLOSED);
    List<Instant> afterClosure =
        times.stream().filter(time -> !time.isBefore(closedUntil)).toList();
    return specialHours.findByLocationIdAndDateBetweenOrderByDate(locationId, date, date).stream()
        .findFirst()
        .map(special -> {
          BusinessHours thatDay = only(location, special);
          return afterClosure.stream().filter(thatDay::isOpenAt).toList();
        })
        .orElse(afterClosure);
  }

  /** The location's hours if it opened on that date alone, so nothing else keeps a time open. */
  private static BusinessHours only(Location location, SpecialHours special) {
    return new BusinessHours(
        location.getTimeZone(),
        List.of(),
        Map.of(special.getDate(), special.window()),
        Duration.ZERO,
        BusinessHours.NOT_CLOSED,
        true);
  }
}
