package dev.manish.dishpatch.reservation.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.reservation.ReservationBooked;
import dev.manish.dishpatch.reservation.ReservationCancelled;
import dev.manish.dishpatch.reservation.ReservationChanged;
import dev.manish.dishpatch.reservation.ReservationStatus;
import dev.manish.dishpatch.reservation.ReservationView.Guest;
import dev.manish.dishpatch.reservation.application.StaffReservations.Entry;
import dev.manish.dishpatch.reservation.application.StaffReservations.Wanted;
import dev.manish.dishpatch.reservation.domain.BookingRules;
import dev.manish.dishpatch.reservation.domain.Reservation;
import dev.manish.dishpatch.reservation.domain.ReservationErrorCode;
import dev.manish.dishpatch.reservation.domain.ReservationSettings;
import dev.manish.dishpatch.reservation.domain.Stay;
import dev.manish.dishpatch.reservation.infrastructure.ReservationRepository;
import dev.manish.dishpatch.reservation.infrastructure.ReservationSettingsRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.LocationScopeErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

class StaffReservationsTest {

  private static final Instant NOW = Instant.parse("2027-03-08T18:00:00Z");
  private static final LocalDateTime SIX = LocalDateTime.parse("2027-03-12T18:00:00");
  private static final Instant SIX_IN_CHICAGO = Instant.parse("2027-03-13T00:00:00Z");
  private static final Duration STAY = Duration.ofMinutes(90);
  private static final Guest BO = new Guest("Bo", Optional.empty(), "+12175550123", "Birthday");

  private final UUID location = UUID.randomUUID();
  private final StaffMember staff = StaffMember.at(UUID.randomUUID(), Set.of(location));
  private final ReservationRepository reservations = mock(ReservationRepository.class);
  private final ReservationSettingsRepository settings = mock(ReservationSettingsRepository.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final StaffReservations service =
      new StaffReservations(
          reservations, settings, locations, events, Clock.fixed(NOW, ZoneOffset.UTC));

  @BeforeEach
  void locationInChicagoSeatsTen() {
    LocationProfile profile = mock(LocationProfile.class);
    when(profile.timeZone()).thenReturn(ZoneId.of("America/Chicago"));
    when(locations.find(location)).thenReturn(Optional.of(profile));
    ReservationSettings stored = new ReservationSettings(location);
    stored.change(new BookingRules(false, 30, 90, 2, 6, 10, 60, 14), List.of(), true);
    when(settings.findLockedByLocationId(location)).thenReturn(Optional.of(stored));
    when(reservations.save(any()))
        .thenAnswer(call -> {
          Reservation saved = call.getArgument(0);
          ReflectionTestUtils.setField(saved, "id", UUID.randomUUID());
          return saved;
        });
  }

  @Test
  void add_booksAnyTimeAndSize_evenWhileOnlineBookingIsOff_withoutTellingTheLocation() {
    Entry added = service.add(staff, location, new Wanted(SIX, 9, false), BO);

    assertThat(added.reservation().startsAt()).isEqualTo(SIX_IN_CHICAGO);
    assertThat(added.reservation().status()).isEqualTo(ReservationStatus.BOOKED);
    assertThat(added.reservation().guest()).isEqualTo(BO);
    UUID id = added.reservation().id();
    verify(events).publishEvent(new ReservationBooked(id, false, false));
    verify(events).publishEvent(ReservationAudit.of("RESERVATION_ADDED", id));
    verify(events, never()).publishEvent(ReservationAudit.of("RESERVATION_OVER_GUEST_LIMIT", id));
  }

  @Test
  void add_overTheGuestLimit_warnsFirst_thenGoesAhead_andIsAudited() {
    present(new Stay(SIX_IN_CHICAGO, SIX_IN_CHICAGO.plus(STAY), 8));

    refusedWith(
        ReservationErrorCode.GUEST_LIMIT_EXCEEDED,
        () -> service.add(staff, location, new Wanted(SIX, 3, false), BO));
    verify(reservations, never()).save(any());

    UUID id = service.add(staff, location, new Wanted(SIX, 3, true), BO).reservation().id();
    verify(events).publishEvent(ReservationAudit.of("RESERVATION_OVER_GUEST_LIMIT", id));
  }

  @Test
  void add_atLocationWithoutLimit_isNeverWarned() {
    when(settings.findLockedByLocationId(location)).thenReturn(Optional.empty());
    present(new Stay(SIX_IN_CHICAGO, SIX_IN_CHICAGO.plus(STAY), 500));

    assertThat(service.add(staff, location, new Wanted(SIX, 3, false), BO)).isNotNull();
  }

  @Test
  void add_timeThatIsOverOrTooFarAhead_isRefused_butPartyThatJustArrivedIsNot() {
    LocalDateTime noon = LocalDateTime.parse("2027-03-08T12:00:00");

    for (LocalDateTime time : List.of(noon.minus(STAY), noon.plusDays(366))) {
      refusedWith(
          ReservationErrorCode.INVALID_RESERVATION_TIME,
          () -> service.add(staff, location, new Wanted(time, 2, false), BO));
    }
    assertThat(service.add(staff, location, new Wanted(noon.minusMinutes(20), 2, false), BO))
        .isNotNull();
  }

  @Test
  void change_movesTheParty_keepsItsLength_andTellsTheGuest() {
    Reservation booked = stored(4);

    Entry changed =
        service.change(
            staff, location, booked.getId(), ifMatch(0), new Wanted(SIX.plusHours(1), 5, false));

    assertThat(changed.reservation().partySize()).isEqualTo(5);
    Instant seven = SIX_IN_CHICAGO.plus(Duration.ofHours(1));
    assertThat(booked.getStay()).isEqualTo(new Stay(seven, seven.plus(STAY), 5));
    verify(events).publishEvent(new ReservationChanged(booked.getId()));
    verify(events).publishEvent(ReservationAudit.of("RESERVATION_CHANGED", booked.getId()));
  }

  @Test
  void change_toTheSameTimeAndSize_changesNothing() {
    Reservation booked = stored(4);

    service.change(staff, location, booked.getId(), ifMatch(0), new Wanted(SIX, 4, false));

    verifyNoInteractions(events);
  }

  @Test
  void change_doesNotCountThePartyTwice_andLetsItShrinkWhileOverTheLimit() {
    Reservation booked = stored(4);
    Stay itself = booked.getStay();
    present(itself, new Stay(itself.from(), itself.to(), 6));
    // The four give up their seats, so five and the other six are eleven.
    refusedWith(
        ReservationErrorCode.GUEST_LIMIT_EXCEEDED,
        () ->
            service.change(staff, location, booked.getId(), ifMatch(0), new Wanted(SIX, 5, false)));

    present(itself, new Stay(itself.from(), itself.to(), 20));
    service.change(staff, location, booked.getId(), ifMatch(0), new Wanted(SIX, 3, false));

    assertThat(booked.getStay().guests()).isEqualTo(3);
  }

  @Test
  void change_needsTheVersionRead_andPartyThatIsStillExpected() {
    Reservation booked = stored(4);
    Wanted later = new Wanted(SIX.plusHours(1), 4, false);

    refusedWith(
        PlatformErrorCode.PRECONDITION_FAILED,
        () -> service.change(staff, location, booked.getId(), ifMatch(7), later));
    booked.become(ReservationStatus.SEATED);
    refusedWith(
        ReservationErrorCode.RESERVATION_STATUS_NOT_ALLOWED,
        () -> service.change(staff, location, booked.getId(), ifMatch(0), later));
  }

  @Test
  void move_followsTheParty_andIsAudited() {
    Reservation booked = stored(4);

    assertThat(move(booked, ReservationStatus.SEATED).reservation().status())
        .isEqualTo(ReservationStatus.SEATED);
    move(booked, ReservationStatus.COMPLETED);

    verify(events).publishEvent(ReservationAudit.of("RESERVATION_SEATED", booked.getId()));
    verify(events).publishEvent(ReservationAudit.of("RESERVATION_COMPLETED", booked.getId()));
    refusedWith(
        ReservationErrorCode.RESERVATION_STATUS_NOT_ALLOWED,
        () -> move(booked, ReservationStatus.CANCELLED));
  }

  @Test
  void move_cancellationTellsTheGuest_unlessTheirTimeHasPassed() {
    Reservation ahead = stored(4);
    move(ahead, ReservationStatus.CANCELLED);
    verify(events).publishEvent(new ReservationCancelled(ahead.getId(), true, false));

    clearInvocations(events);
    Reservation due = stored(4, NOW);
    move(due, ReservationStatus.CANCELLED);
    verify(events).publishEvent(new ReservationCancelled(due.getId(), false, false));
  }

  @Test
  void move_lateParty_takesItsSeatsBack_afterWarningWhenTheyAreGone() {
    Reservation late = stored(4);
    move(late, ReservationStatus.NO_SHOW);
    present(new Stay(late.getStay().from(), late.getStay().to(), 8));

    refusedWith(
        ReservationErrorCode.GUEST_LIMIT_EXCEEDED, () -> move(late, ReservationStatus.SEATED));
    service.move(staff, location, late.getId(), ifMatch(0), ReservationStatus.SEATED, true);

    assertThat(late.getStatus()).isEqualTo(ReservationStatus.SEATED);
  }

  @Test
  void on_readsTheLocationsOwnDay() {
    PageRequest page = PageRequest.of(0, 50);
    Reservation booked = stored(4);
    when(reservations.findByLocationIdAndStartsAtGreaterThanEqualAndStartsAtLessThan(
            location,
            Instant.parse("2027-03-12T06:00:00Z"),
            Instant.parse("2027-03-13T06:00:00Z"),
            page))
        .thenReturn(new PageImpl<>(List.of(booked)));

    assertThat(service.on(staff, location, LocalDate.parse("2027-03-12"), page))
        .extracting(entry -> entry.reservation().id())
        .containsExactly(booked.getId());
  }

  @Test
  void everyAction_needsTheCallersOwnLocation_andReservationThere() {
    StaffMember elsewhere = StaffMember.at(UUID.randomUUID(), Set.of(UUID.randomUUID()));
    UUID booked = stored(4).getId();

    refusedWith(
        LocationScopeErrorCode.LOCATION_NOT_ASSIGNED,
        () -> service.read(elsewhere, location, booked));
    refusedWith(
        LocationScopeErrorCode.LOCATION_NOT_ASSIGNED,
        () -> service.add(elsewhere, location, new Wanted(SIX, 2, false), BO));
    refusedWith(
        PlatformErrorCode.NOT_FOUND, () -> service.read(staff, location, UUID.randomUUID()));
  }

  private Entry move(Reservation reservation, ReservationStatus status) {
    return service.move(staff, location, reservation.getId(), ifMatch(0), status, false);
  }

  private Reservation stored(int partySize) {
    return stored(partySize, SIX_IN_CHICAGO);
  }

  private Reservation stored(int partySize, Instant startsAt) {
    Reservation reservation =
        reservations.save(
            new Reservation(
                location,
                Optional.empty(),
                new Stay(startsAt, startsAt.plus(STAY), partySize),
                BO));
    when(reservations.findByIdAndLocationId(reservation.getId(), location))
        .thenReturn(Optional.of(reservation));
    return reservation;
  }

  private void present(Stay... stays) {
    when(reservations.findStays(eq(location), eq(ReservationStatus.HOLDING_SEATS), any(), any()))
        .thenReturn(List.of(stays));
  }

  private static IfMatch ifMatch(long version) {
    return IfMatch.require(IfMatch.etag(version).formattedTag());
  }

  private static void refusedWith(ErrorCode code, ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            DomainException.class, refused -> assertThat(refused.code()).isEqualTo(code));
  }
}
