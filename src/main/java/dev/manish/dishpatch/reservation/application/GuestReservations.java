package dev.manish.dishpatch.reservation.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.reservation.ReservationBooked;
import dev.manish.dishpatch.reservation.ReservationCancelled;
import dev.manish.dishpatch.reservation.ReservationStatus;
import dev.manish.dishpatch.reservation.ReservationView;
import dev.manish.dishpatch.reservation.ReservationView.Guest;
import dev.manish.dishpatch.reservation.Reservations;
import dev.manish.dishpatch.reservation.domain.BookingRules;
import dev.manish.dishpatch.reservation.domain.Reservation;
import dev.manish.dishpatch.reservation.domain.ReservationErrorCode;
import dev.manish.dishpatch.reservation.domain.ReservationLink;
import dev.manish.dishpatch.reservation.domain.ReservationSettings;
import dev.manish.dishpatch.reservation.domain.Stay;
import dev.manish.dishpatch.reservation.infrastructure.ReservationLinkRepository;
import dev.manish.dishpatch.reservation.infrastructure.ReservationRepository;
import dev.manish.dishpatch.reservation.infrastructure.ReservationSettingsRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.idempotency.IdempotentOperation;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequests;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Guests find a time, book it for their party, and see or cancel the booking by a private link
 * (KAN-303). A booking under the location's guest limit is confirmed at once.
 */
@Service
public class GuestReservations implements Reservations {

  /** How long after the visit a link keeps working, as long as a guest order's link does. */
  static final Duration LINK_VALIDITY = Duration.ofDays(30);

  /**
   * The most coming bookings one email or phone may hold at a location (KAN-329). A guest who needs
   * more calls the restaurant, whose staff have no such limit.
   */
  static final int MAX_OPEN_PER_GUEST = 5;

  private final ReservationSettingsRepository settings;
  private final ReservationRepository reservations;
  private final ReservationLinkRepository links;
  private final OpenTimes openTimes;
  private final LocationProfiles locations;
  private final IdempotentRequests idempotentRequests;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param settings the locations' settings
   * @param reservations the bookings
   * @param links the private links to them
   * @param openTimes finds the times a party can book
   * @param locations reads a location's name, phone and time zone
   * @param idempotentRequests runs each booking request once per key
   * @param events publishes new bookings
   * @param clock the source of the current time
   */
  GuestReservations(
      ReservationSettingsRepository settings,
      ReservationRepository reservations,
      ReservationLinkRepository links,
      OpenTimes openTimes,
      LocationProfiles locations,
      IdempotentRequests idempotentRequests,
      ApplicationEventPublisher events,
      Clock clock) {
    this.settings = settings;
    this.reservations = reservations;
    this.links = links;
    this.openTimes = openTimes;
    this.locations = locations;
    this.idempotentRequests = idempotentRequests;
    this.events = events;
    this.clock = clock;
  }

  /**
   * What a location books online, for the booking form.
   *
   * @param locationId the location
   * @return whether it takes reservations, for which parties and until when
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} for an unknown location
   */
  @Transactional(readOnly = true)
  public Options options(UUID locationId) {
    ZoneId zone = location(locationId).timeZone();
    BookingRules rules =
        settings
            .findByLocationId(locationId)
            .map(ReservationSettings::getRules)
            .orElse(BookingRules.DEFAULT);
    LocalDate today = LocalDate.ofInstant(clock.instant(), zone);
    return new Options(rules, today, today.plusDays(rules.maxDaysAhead()), zone);
  }

  /**
   * The times a party can book on a date.
   *
   * @param locationId the location
   * @param date the local date
   * @param partySize how many guests are coming
   * @return the times, in order
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} for an unknown location,
   *     {@link ReservationErrorCode#RESERVATIONS_OFF} when it takes none, or {@link
   *     ReservationErrorCode#PARTY_SIZE_NOT_ACCEPTED}
   */
  @Transactional(readOnly = true)
  public Times times(UUID locationId, LocalDate date, int partySize) {
    LocationProfile location = location(locationId);
    ReservationSettings open =
        accepting(settings.findByLocationId(locationId), location, partySize);
    return new Times(
        openTimes.on(locationId, location.timeZone(), open, date, partySize), location.timeZone());
  }

  /**
   * Books a time, or returns the booking an earlier request with the same key made.
   *
   * @param request what to book
   * @param customerId the signed-in customer, or empty for a guest
   * @param idempotencyKey the client's key for this request
   * @return the booking, with a token for its private link
   * @throws DomainException as {@link #times} does, with {@link
   *     ReservationErrorCode#RESERVATION_TIME_UNAVAILABLE} when the party cannot have the time,
   *     with {@link ReservationErrorCode#TOO_MANY_OPEN_RESERVATIONS} when the guest holds the most,
   *     or with the idempotency codes for a missing, reused or unfinished key
   */
  @Transactional
  public Booked book(Booking request, Optional<UUID> customerId, String idempotencyKey) {
    String caller =
        customerId.map(UUID::toString).orElseGet(() -> "guest:%s".formatted(request.email()));
    IdempotentResponse<BookedId> response =
        idempotentRequests.run(
            IdempotentRequest.of(
                IdempotentOperation.CREATE_RESERVATION, caller, idempotencyKey, request),
            HttpStatus.CREATED,
            BookedId.class,
            () -> write(request, customerId));
    UUID id = response.body().reservationId();
    return new Booked(
        detail(reservations.findById(id).orElseThrow(GuestReservations::notFound)),
        issueLink(id),
        response.replayed());
  }

  private BookedId write(Booking request, Optional<UUID> customerId) {
    UUID locationId = request.locationId();
    LocationProfile location = location(locationId);
    // The lock makes bookings for one location take turns, so the guests are counted after every
    // earlier booking has committed.
    ReservationSettings open =
        accepting(settings.findLockedByLocationId(locationId), location, request.partySize());
    Instant from = request.startsAt();
    LocalDate date = LocalDate.ofInstant(from, location.timeZone());
    // A time after midnight can belong to the seating hours that started the day before.
    boolean available =
        Stream.of(date, date.minusDays(1))
            .anyMatch(day ->
                openTimes
                    .on(locationId, location.timeZone(), open, day, request.partySize())
                    .contains(from));
    if (!available) {
      throw new DomainException(
          ReservationErrorCode.RESERVATION_TIME_UNAVAILABLE,
          "This time is not available for your party. Pick another time.");
    }
    if (reservations.countComing(locationId, clock.instant(), request.email(), request.phone())
        >= MAX_OPEN_PER_GUEST) {
      throw new DomainException(
          ReservationErrorCode.TOO_MANY_OPEN_RESERVATIONS,
          "You already have %d reservations coming up here. Call %s to book another."
              .formatted(MAX_OPEN_PER_GUEST, location.phone()));
    }
    Instant to = from.plus(Duration.ofMinutes(open.getRules().stayMinutes()));
    Reservation saved =
        reservations.save(
            new Reservation(
                locationId,
                customerId,
                new Stay(from, to, request.partySize()),
                new Guest(
                    request.name(),
                    Optional.of(request.email()),
                    request.phone(),
                    request.note())));
    events.publishEvent(new ReservationBooked(saved.getId(), open.sendsBookingEmails(), true));
    return new BookedId(saved.getId());
  }

  /**
   * The booking a private link opens.
   *
   * @param token the token from the link
   * @return the booking
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} when no booking has that link
   *     or the link has run out
   */
  @Transactional(readOnly = true)
  public Detail byLink(String token) {
    return detail(live(token, reservations::findById));
  }

  /**
   * Cancels the booking a private link opens. Cancelling twice changes nothing.
   *
   * @param token the token from the link
   * @return the booking as it stands now
   * @throws DomainException as {@link #byLink} does, or with {@link
   *     ReservationErrorCode#RESERVATION_NOT_CANCELLABLE} once the party's time has come
   */
  @Transactional
  public Detail cancelByLink(String token) {
    Reservation reservation = live(token, reservations::findLockedById);
    if (reservation.getStatus() != ReservationStatus.CANCELLED) {
      if (!cancellable(reservation)) {
        throw new DomainException(
            ReservationErrorCode.RESERVATION_NOT_CANCELLABLE,
            "It is too late to cancel online. Call the restaurant at %s."
                .formatted(location(reservation.getLocationId()).phone()));
      }
      reservation.become(ReservationStatus.CANCELLED);
      UUID id = reservation.getId();
      boolean tellLocation =
          settings
              .findByLocationId(reservation.getLocationId())
              .map(ReservationSettings::sendsBookingEmails)
              .orElse(true);
      events.publishEvent(new ReservationCancelled(id, false, tellLocation));
      events.publishEvent(ReservationAudit.of("RESERVATION_CANCELLED", id));
    }
    return detail(reservation);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<ReservationView> find(UUID reservationId) {
    return reservations.findById(reservationId).map(GuestReservations::view);
  }

  @Override
  @Transactional
  public String issueLink(UUID reservationId) {
    String token = OpaqueTokens.generate();
    links.save(new ReservationLink(reservationId, OpaqueTokens.hash(token)));
    return token;
  }

  private Reservation live(String token, Function<UUID, Optional<Reservation>> read) {
    return links
        .findByTokenHash(OpaqueTokens.hash(token))
        .flatMap(link -> read.apply(link.getReservationId()))
        .filter(found -> found.getStay().to().plus(LINK_VALIDITY).isAfter(clock.instant()))
        .orElseThrow(GuestReservations::notFound);
  }

  private boolean cancellable(Reservation reservation) {
    return reservation.getStatus() == ReservationStatus.BOOKED
        && reservation.getStay().from().isAfter(clock.instant());
  }

  private LocationProfile location(UUID locationId) {
    return locations
        .find(locationId)
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such location"));
  }

  private static ReservationSettings accepting(
      Optional<ReservationSettings> found, LocationProfile location, int partySize) {
    ReservationSettings open =
        found
            .filter(stored -> stored.getRules().enabled())
            .orElseThrow(() ->
                new DomainException(
                    ReservationErrorCode.RESERVATIONS_OFF,
                    "%s takes no online reservations. Call %s."
                        .formatted(location.name(), location.phone())));
    BookingRules rules = open.getRules();
    if (partySize < rules.minPartySize() || partySize > rules.maxPartySize()) {
      throw new DomainException(
          ReservationErrorCode.PARTY_SIZE_NOT_ACCEPTED,
          "%s books parties of %d to %d online. For other parties, call %s."
              .formatted(
                  location.name(), rules.minPartySize(), rules.maxPartySize(), location.phone()));
    }
    return open;
  }

  private Detail detail(Reservation reservation) {
    // An archived location keeps its old bookings, whose links still open.
    Optional<LocationProfile> location = locations.find(reservation.getLocationId());
    return new Detail(
        view(reservation),
        location.map(LocationProfile::name),
        location.map(LocationProfile::phone),
        location.map(LocationProfile::timeZone),
        cancellable(reservation));
  }

  static ReservationView view(Reservation reservation) {
    Stay stay = reservation.getStay();
    return new ReservationView(
        reservation.getId(),
        reservation.getLocationId(),
        reservation.getStatus(),
        stay.guests(),
        stay.from(),
        reservation.getGuest());
  }

  private static DomainException notFound() {
    return new DomainException(PlatformErrorCode.NOT_FOUND, "No such reservation");
  }

  /**
   * What a location books online.
   *
   * @param rules what it accepts
   * @param firstDate today, in the location's zone
   * @param lastDate the last date guests may book
   * @param zone the location's time zone
   */
  public record Options(BookingRules rules, LocalDate firstDate, LocalDate lastDate, ZoneId zone) {}

  /**
   * The times a party can book on a date.
   *
   * @param startsAt the times, in order
   * @param zone the location's time zone
   */
  public record Times(List<Instant> startsAt, ZoneId zone) {}

  /**
   * What a guest asks to book.
   *
   * @param locationId the location
   * @param startsAt one of the times offered
   * @param partySize how many guests are coming
   * @param name the guest's name
   * @param email where the confirmation goes
   * @param phone the guest's phone, in E.164 form
   * @param note what the restaurant should know; empty when nothing
   */
  public record Booking(
      UUID locationId,
      Instant startsAt,
      int partySize,
      String name,
      String email,
      String phone,
      String note) {

    /** Leaves the contact details out, which are personal data. */
    @Override
    public String toString() {
      return "Booking[locationId=%s, startsAt=%s, partySize=%d]"
          .formatted(locationId, startsAt, partySize);
    }
  }

  /**
   * What a retry of a booking request reads back.
   *
   * @param reservationId the booking it made
   */
  record BookedId(UUID reservationId) {}

  /**
   * A new booking.
   *
   * @param detail the booking
   * @param linkToken the token that opens it by link
   * @param replayed whether an earlier request with the same key made it
   */
  public record Booked(Detail detail, String linkToken, boolean replayed) {}

  /**
   * A booking as its guest sees it. The location's details are empty once it is archived.
   *
   * @param reservation the booking
   * @param locationName the restaurant's name
   * @param locationPhone its phone number
   * @param zone its time zone
   * @param cancellable whether the guest may still cancel it online
   */
  public record Detail(
      ReservationView reservation,
      Optional<String> locationName,
      Optional<String> locationPhone,
      Optional<ZoneId> zone,
      boolean cancellable) {}
}
