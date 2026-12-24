package dev.manish.dishpatch.reservation.application;

import dev.manish.dishpatch.location.LocationSpecialHours;
import dev.manish.dishpatch.reservation.ReservationStatus;
import dev.manish.dishpatch.reservation.domain.BookingRules;
import dev.manish.dishpatch.reservation.domain.ReservationBlock;
import dev.manish.dishpatch.reservation.domain.ReservationSettings;
import dev.manish.dishpatch.reservation.domain.SeatingTimes;
import dev.manish.dishpatch.reservation.domain.Stay;
import dev.manish.dishpatch.reservation.infrastructure.ReservationBlockRepository;
import dev.manish.dishpatch.reservation.infrastructure.ReservationRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The times a party can still book on a date: offered by the location's settings, not closed by its
 * special hours or a block, and with room under the guest limit for the party's whole stay. Finding
 * times and booking one both ask here, so a guest can book exactly what they were shown.
 */
@Component
class OpenTimes {

  private final ReservationRepository reservations;
  private final ReservationBlockRepository blocks;
  private final LocationSpecialHours specialHours;
  private final Clock clock;

  /**
   * Creates the finder.
   *
   * @param reservations the bookings that hold seats
   * @param blocks the times locations block
   * @param specialHours the locations' holiday closures and one-off hours
   * @param clock the source of the current time
   */
  OpenTimes(
      ReservationRepository reservations,
      ReservationBlockRepository blocks,
      LocationSpecialHours specialHours,
      Clock clock) {
    this.reservations = reservations;
    this.blocks = blocks;
    this.specialHours = specialHours;
    this.clock = clock;
  }

  /**
   * The times a party can book.
   *
   * @param locationId the location
   * @param zone its time zone
   * @param settings its reservation settings
   * @param date the local date
   * @param partySize how many guests are coming
   * @return the times, in order
   */
  List<Instant> on(
      UUID locationId, ZoneId zone, ReservationSettings settings, LocalDate date, int partySize) {
    BookingRules rules = settings.getRules();
    List<Instant> offered =
        specialHours.keepOpen(
            locationId,
            date,
            SeatingTimes.on(date, rules, settings.getHours(), zone, clock.instant()));
    if (offered.isEmpty()) {
      return offered;
    }
    Duration length = Duration.ofMinutes(rules.stayMinutes());
    Instant first = offered.getFirst();
    Instant last = offered.getLast().plus(length);
    List<ReservationBlock> blocked =
        blocks.findByLocationIdAndStartsAtBeforeAndEndsAtAfter(locationId, last, first);
    List<Stay> booked =
        reservations.findStays(locationId, ReservationStatus.HOLDING_SEATS, first, last);
    return offered.stream()
        .filter(time -> {
          Stay stay = new Stay(time, time.plus(length), partySize);
          return blocked.stream().noneMatch(block -> block.touches(stay))
              && stay.peakWith(booked) <= rules.guestLimit();
        })
        .toList();
  }
}
