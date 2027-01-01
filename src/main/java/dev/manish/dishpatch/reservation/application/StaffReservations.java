package dev.manish.dishpatch.reservation.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.reservation.ReservationBooked;
import dev.manish.dishpatch.reservation.ReservationCancelled;
import dev.manish.dishpatch.reservation.ReservationChanged;
import dev.manish.dishpatch.reservation.ReservationStatus;
import dev.manish.dishpatch.reservation.ReservationView;
import dev.manish.dishpatch.reservation.ReservationView.Guest;
import dev.manish.dishpatch.reservation.domain.BookingRules;
import dev.manish.dishpatch.reservation.domain.Reservation;
import dev.manish.dishpatch.reservation.domain.ReservationErrorCode;
import dev.manish.dishpatch.reservation.domain.ReservationSettings;
import dev.manish.dishpatch.reservation.domain.Stay;
import dev.manish.dishpatch.reservation.infrastructure.ReservationRepository;
import dev.manish.dishpatch.reservation.infrastructure.ReservationSettingsRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Staff see who is coming to their location, take bookings by phone and keep them right (KAN-305).
 * Seating hours, blocks and party sizes are for guests booking online; staff know their dining room
 * and answer only to the guest limit, which they may pass once they were warned.
 */
@Service
public class StaffReservations {

  /** The furthest ahead staff may book, which catches a mistyped year. */
  static final Duration FURTHEST = Duration.ofDays(365);

  private final ReservationRepository reservations;
  private final ReservationSettingsRepository settings;
  private final LocationProfiles locations;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param reservations the bookings
   * @param settings the locations' guest limits
   * @param locations tells whether a location exists and its time zone
   * @param events publishes changes and audit events
   * @param clock the source of the current time
   */
  StaffReservations(
      ReservationRepository reservations,
      ReservationSettingsRepository settings,
      LocationProfiles locations,
      ApplicationEventPublisher events,
      Clock clock) {
    this.reservations = reservations;
    this.settings = settings;
    this.locations = locations;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Pages the reservations that start on a date.
   *
   * @param staff the signed-in staff member
   * @param locationId the location
   * @param date the date on the location's calendar
   * @param pageable the page and sort
   * @return one page of reservations, whatever their status
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} for an unknown location, or
   *     with {@link
   *     dev.manish.dishpatch.shared.security.LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} for
   *     staff of another location
   */
  @Transactional(readOnly = true)
  public Page<Entry> on(StaffMember staff, UUID locationId, LocalDate date, Pageable pageable) {
    ZoneId zone = requireLocation(staff, locationId);
    return reservations
        .findByLocationIdAndStartsAtGreaterThanEqualAndStartsAtLessThan(
            locationId,
            date.atStartOfDay(zone).toInstant(),
            date.plusDays(1).atStartOfDay(zone).toInstant(),
            pageable)
        .map(found -> entry(found, zone));
  }

  /**
   * One reservation.
   *
   * @param staff the signed-in staff member
   * @param locationId the location
   * @param reservationId the reservation
   * @return the reservation
   * @throws DomainException as {@link #on} does, or with {@link PlatformErrorCode#NOT_FOUND} when
   *     the location has no such reservation
   */
  @Transactional(readOnly = true)
  public Entry read(StaffMember staff, UUID locationId, UUID reservationId) {
    ZoneId zone = requireLocation(staff, locationId);
    return entry(find(locationId, reservationId), zone);
  }

  /**
   * Adds a booking taken by phone or in person.
   *
   * @param staff the signed-in staff member
   * @param locationId the location
   * @param wanted when the party comes and how many
   * @param guest who booked
   * @return the booking
   * @throws DomainException as {@link #on} does, with {@link
   *     ReservationErrorCode#INVALID_RESERVATION_TIME}, or with {@link
   *     ReservationErrorCode#GUEST_LIMIT_EXCEEDED} unless staff chose to go over the limit
   */
  @Transactional
  public Entry add(StaffMember staff, UUID locationId, Wanted wanted, Guest guest) {
    final ZoneId zone = requireLocation(staff, locationId);
    BookingRules rules = lockRules(locationId);
    Stay stay = stay(wanted, zone, Duration.ofMinutes(rules.stayMinutes()));
    final boolean over = overLimit(locationId, rules, stay, Optional.empty());
    warn(over, wanted.allowOverLimit(), rules);
    Reservation saved =
        reservations.save(new Reservation(locationId, Optional.empty(), stay, guest));
    events.publishEvent(new ReservationBooked(saved.getId(), false, false));
    audit("RESERVATION_ADDED", saved.getId(), over);
    return entry(saved, zone);
  }

  /**
   * Changes when a booked party comes or how many. The guest is told when something changed.
   *
   * @param staff the signed-in staff member
   * @param locationId the location
   * @param reservationId the reservation
   * @param precondition the version the caller last read
   * @param wanted the new time and party size
   * @return the reservation with its new version
   * @throws DomainException as {@link #read} and {@link #add} do, with {@link
   *     PlatformErrorCode#PRECONDITION_FAILED} when the reservation changed since the caller read
   *     it, or with {@link ReservationErrorCode#RESERVATION_STATUS_NOT_ALLOWED} once the party is
   *     no longer just expected
   */
  @Transactional
  public Entry change(
      StaffMember staff, UUID locationId, UUID reservationId, IfMatch precondition, Wanted wanted) {
    final ZoneId zone = requireLocation(staff, locationId);
    final BookingRules rules = lockRules(locationId);
    Reservation reservation = find(locationId, reservationId);
    precondition.check(reservation.getVersion());
    if (reservation.getStatus() != ReservationStatus.BOOKED) {
      throw new DomainException(
          ReservationErrorCode.RESERVATION_STATUS_NOT_ALLOWED,
          "Only a booked party's time and size can change; this one is %s"
              .formatted(reservation.getStatus()));
    }
    Stay before = reservation.getStay();
    Stay after = stay(wanted, zone, Duration.between(before.from(), before.to()));
    if (after.equals(before)) {
      return entry(reservation, zone);
    }
    // A smaller party at the same time needs no warning, even while the time is over the limit.
    final boolean over =
        !(after.from().equals(before.from()) && after.guests() < before.guests())
            && overLimit(locationId, rules, after, Optional.of(before));
    warn(over, wanted.allowOverLimit(), rules);
    reservation.move(after);
    reservations.flush();
    events.publishEvent(new ReservationChanged(reservationId));
    audit("RESERVATION_CHANGED", reservationId, over);
    return entry(reservation, zone);
  }

  /**
   * Moves a reservation to another status. The guest is told of a cancellation, unless their time
   * has passed.
   *
   * @param staff the signed-in staff member
   * @param locationId the location
   * @param reservationId the reservation
   * @param precondition the version the caller last read
   * @param status the status asked for
   * @param allowOverLimit whether a party that takes its seats back may go over the guest limit
   * @return the reservation with its new version
   * @throws DomainException as {@link #change} does
   */
  @Transactional
  public Entry move(
      StaffMember staff,
      UUID locationId,
      UUID reservationId,
      IfMatch precondition,
      ReservationStatus status,
      boolean allowOverLimit) {
    final ZoneId zone = requireLocation(staff, locationId);
    final BookingRules rules = lockRules(locationId);
    Reservation reservation = find(locationId, reservationId);
    precondition.check(reservation.getVersion());
    ReservationStatus before = reservation.getStatus();
    if (!before.canBecome(status)) {
      throw new DomainException(
          ReservationErrorCode.RESERVATION_STATUS_NOT_ALLOWED,
          "A reservation that is %s cannot become %s".formatted(before, status));
    }
    final boolean over =
        status.holdsSeats()
            && !before.holdsSeats()
            && overLimit(locationId, rules, reservation.getStay(), Optional.empty());
    warn(over, allowOverLimit, rules);
    reservation.become(status);
    reservations.flush();
    if (status == ReservationStatus.CANCELLED) {
      boolean stillAhead = reservation.getStay().from().isAfter(clock.instant());
      events.publishEvent(new ReservationCancelled(reservationId, stillAhead, false));
    }
    audit("RESERVATION_%s".formatted(status), reservationId, over);
    return entry(reservation, zone);
  }

  /**
   * The location's rules, with its bookings taking turns until the transaction ends. A location
   * that never set any gets the defaults, whose guest limit of zero means none is set.
   */
  private BookingRules lockRules(UUID locationId) {
    return settings
        .findLockedByLocationId(locationId)
        .map(ReservationSettings::getRules)
        .orElse(BookingRules.DEFAULT);
  }

  private Stay stay(Wanted wanted, ZoneId zone, Duration length) {
    Instant from = wanted.time().atZone(zone).toInstant();
    Instant now = clock.instant();
    if (!from.plus(length).isAfter(now) || from.isAfter(now.plus(FURTHEST))) {
      throw new DomainException(
          ReservationErrorCode.INVALID_RESERVATION_TIME,
          "The time must not be over or more than %d days away".formatted(FURTHEST.toDays()));
    }
    return new Stay(from, from.plus(length), wanted.partySize());
  }

  /**
   * Whether a stay would put more guests in at once than the limit.
   *
   * @param replaced the stay the party holds now, which it gives up
   */
  private boolean overLimit(
      UUID locationId, BookingRules rules, Stay stay, Optional<Stay> replaced) {
    if (rules.guestLimit() == 0) {
      return false;
    }
    List<Stay> others =
        new ArrayList<>(
            reservations.findStays(
                locationId, ReservationStatus.HOLDING_SEATS, stay.from(), stay.to()));
    replaced.ifPresent(others::remove);
    return stay.peakWith(others) > rules.guestLimit();
  }

  private static void warn(boolean over, boolean allowed, BookingRules rules) {
    if (over && !allowed) {
      throw new DomainException(
          ReservationErrorCode.GUEST_LIMIT_EXCEEDED,
          "This puts more than %d guests in at once. Send allowOverLimit to go ahead."
              .formatted(rules.guestLimit()));
    }
  }

  private void audit(String action, UUID reservationId, boolean overLimit) {
    events.publishEvent(ReservationAudit.of(action, reservationId));
    if (overLimit) {
      events.publishEvent(ReservationAudit.of("RESERVATION_OVER_GUEST_LIMIT", reservationId));
    }
  }

  private Reservation find(UUID locationId, UUID reservationId) {
    return reservations
        .findByIdAndLocationId(reservationId, locationId)
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such reservation"));
  }

  private ZoneId requireLocation(StaffMember staff, UUID locationId) {
    staff.requireWorksAt(locationId);
    return locations
        .find(locationId)
        .map(LocationProfile::timeZone)
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such location"));
  }

  private static Entry entry(Reservation reservation, ZoneId zone) {
    return new Entry(GuestReservations.view(reservation), zone, reservation.getVersion());
  }

  /**
   * When a party comes and how many.
   *
   * @param time the time on the location's clock
   * @param partySize how many guests are coming
   * @param allowOverLimit whether staff chose to go over the guest limit
   */
  public record Wanted(LocalDateTime time, int partySize, boolean allowOverLimit) {}

  /**
   * A reservation in the staff list.
   *
   * @param reservation the reservation
   * @param zone the location's time zone
   * @param version the version, for a conditional change
   */
  public record Entry(ReservationView reservation, ZoneId zone, long version) {}
}
