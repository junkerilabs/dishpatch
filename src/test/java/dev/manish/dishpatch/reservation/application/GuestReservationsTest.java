package dev.manish.dishpatch.reservation.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.location.LocationSpecialHours;
import dev.manish.dishpatch.reservation.ReservationBooked;
import dev.manish.dishpatch.reservation.ReservationCancelled;
import dev.manish.dishpatch.reservation.ReservationStatus;
import dev.manish.dishpatch.reservation.ReservationView.Guest;
import dev.manish.dishpatch.reservation.application.GuestReservations.Booked;
import dev.manish.dishpatch.reservation.application.GuestReservations.BookedId;
import dev.manish.dishpatch.reservation.application.GuestReservations.Booking;
import dev.manish.dishpatch.reservation.application.GuestReservations.Detail;
import dev.manish.dishpatch.reservation.domain.BookingRules;
import dev.manish.dishpatch.reservation.domain.Reservation;
import dev.manish.dishpatch.reservation.domain.ReservationBlock;
import dev.manish.dishpatch.reservation.domain.ReservationErrorCode;
import dev.manish.dishpatch.reservation.domain.ReservationLink;
import dev.manish.dishpatch.reservation.domain.ReservationSettings;
import dev.manish.dishpatch.reservation.domain.SeatingHours;
import dev.manish.dishpatch.reservation.domain.Stay;
import dev.manish.dishpatch.reservation.infrastructure.ReservationBlockRepository;
import dev.manish.dishpatch.reservation.infrastructure.ReservationLinkRepository;
import dev.manish.dishpatch.reservation.infrastructure.ReservationRepository;
import dev.manish.dishpatch.reservation.infrastructure.ReservationSettingsRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequests;
import dev.manish.dishpatch.shared.idempotency.IdempotentResponse;
import dev.manish.dishpatch.shared.security.OpaqueTokens;
import dev.manish.dishpatch.support.TestData;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

class GuestReservationsTest {

  private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");
  private static final Instant NOW = Instant.parse("2027-03-08T18:00:00Z");
  private static final LocalDate FRIDAY = LocalDate.parse("2027-03-12");
  private static final Instant SIX = Instant.parse("2027-03-13T00:00:00Z");
  private static final Instant HALF_PAST_SIX = Instant.parse("2027-03-13T00:30:00Z");
  private static final Instant HALF_PAST_MIDNIGHT = Instant.parse("2027-03-13T06:30:00Z");
  private static final Guest ANA =
      new Guest("Ana", Optional.of(TestData.email()), "+12175550123", "");
  private static final String LINK_PARAM = "tok";

  private final UUID location = UUID.randomUUID();
  private final ReservationSettingsRepository settings = mock(ReservationSettingsRepository.class);
  private final ReservationRepository reservations = mock(ReservationRepository.class);
  private final ReservationLinkRepository links = mock(ReservationLinkRepository.class);
  private final ReservationBlockRepository blocks = mock(ReservationBlockRepository.class);
  private final LocationSpecialHours specialHours = mock(LocationSpecialHours.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final IdempotentRequests idempotentRequests = mock(IdempotentRequests.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
  private final GuestReservations service =
      new GuestReservations(
          settings,
          reservations,
          links,
          new OpenTimes(reservations, blocks, specialHours, clock),
          locations,
          idempotentRequests,
          events,
          clock);

  @BeforeEach
  void locationTakesPartiesOfTwoToSix_onFridayEvenings() {
    LocationProfile profile = mock(LocationProfile.class);
    when(profile.name()).thenReturn("Downtown");
    when(profile.phone()).thenReturn("+12175550100");
    when(profile.timeZone()).thenReturn(CHICAGO);
    when(locations.find(location)).thenReturn(Optional.of(profile));
    settings(true);
    when(specialHours.keepOpen(any(), any(), any())).thenAnswer(call -> call.getArgument(2));
    when(idempotentRequests.run(any(), any(), eq(BookedId.class), any()))
        .thenAnswer(call -> {
          Supplier<BookedId> work = call.getArgument(3);
          return new IdempotentResponse<>(HttpStatus.CREATED, work.get(), false);
        });
    when(reservations.save(any()))
        .thenAnswer(call -> {
          Reservation saved = call.getArgument(0);
          ReflectionTestUtils.setField(saved, "id", UUID.randomUUID());
          when(reservations.findById(saved.getId())).thenReturn(Optional.of(saved));
          when(reservations.findLockedById(saved.getId())).thenReturn(Optional.of(saved));
          return saved;
        });
  }

  @Test
  void options_describeTheForm_andReadAsOffBeforeAnySettings() {
    assertThat(service.options(location).lastDate()).isEqualTo("2027-03-22");

    when(settings.findByLocationId(location)).thenReturn(Optional.empty());
    assertThat(service.options(location).rules()).isEqualTo(BookingRules.DEFAULT);
    refusedWith(PlatformErrorCode.NOT_FOUND, () -> service.options(UUID.randomUUID()));
  }

  @Test
  void times_leaveOutFullOnes_andOnesBlocked() {
    // Ten seats: eight are taken from 6:00 to 7:30 PM, and the restaurant is blocked from 11 PM.
    booked(new Stay(SIX, SIX.plus(Duration.ofMinutes(90)), 8));
    when(blocks.findByLocationIdAndStartsAtBeforeAndEndsAtAfter(eq(location), any(), any()))
        .thenReturn(
            List.of(
                new ReservationBlock(
                    location,
                    Instant.parse("2027-03-13T05:00:00Z"),
                    Instant.parse("2027-03-13T12:00:00Z"),
                    Optional.empty())));

    assertThat(service.times(location, FRIDAY, 2).startsAt())
        .startsWith(SIX, HALF_PAST_SIX)
        .endsWith(Instant.parse("2027-03-13T03:30:00Z"));
    assertThat(service.times(location, FRIDAY, 3).startsAt())
        .startsWith(Instant.parse("2027-03-13T01:30:00Z"));
  }

  @Test
  void times_refuseLocationsThatTakeNone_andPartiesTheyDoNotBook_withThePhoneToCall() {
    refusedWith(
        ReservationErrorCode.PARTY_SIZE_NOT_ACCEPTED, () -> service.times(location, FRIDAY, 1));
    assertThatThrownBy(() -> service.times(location, FRIDAY, 7))
        .hasMessageContaining("2 to 6")
        .hasMessageContaining("+12175550100");

    settings(false);
    refusedWith(ReservationErrorCode.RESERVATIONS_OFF, () -> service.times(location, FRIDAY, 2));
  }

  @Test
  void book_confirmsTheTime_tellsTheOthers_andGivesLink() {
    Booked booked = service.book(booking(HALF_PAST_SIX, 4), Optional.empty(), "key-1");

    assertThat(booked.detail().reservation().status()).isEqualTo(ReservationStatus.BOOKED);
    assertThat(booked.detail().reservation().startsAt()).isEqualTo(HALF_PAST_SIX);
    assertThat(booked.detail().reservation().guest()).isEqualTo(ANA);
    assertThat(booked.detail().cancellable()).isTrue();
    assertThat(booked.linkToken()).isNotBlank();
    verify(events)
        .publishEvent(new ReservationBooked(booked.detail().reservation().id(), true, true));
  }

  @Test
  void book_timeAfterMidnight_belongsToTheEveningBefore() {
    assertThat(
            service
                .book(booking(HALF_PAST_MIDNIGHT, 2), Optional.of(UUID.randomUUID()), "key-1")
                .detail()
                .reservation()
                .startsAt())
        .isEqualTo(HALF_PAST_MIDNIGHT);
  }

  @Test
  void book_timeNotOffered_orJustFilled_isRefused_andNothingIsSaved() {
    refusedWith(
        ReservationErrorCode.RESERVATION_TIME_UNAVAILABLE,
        () -> service.book(booking(SIX.plusSeconds(60), 2), Optional.empty(), "key-1"));

    booked(new Stay(SIX, SIX.plus(Duration.ofMinutes(90)), 9));
    refusedWith(
        ReservationErrorCode.RESERVATION_TIME_UNAVAILABLE,
        () -> service.book(booking(HALF_PAST_SIX, 2), Optional.empty(), "key-2"));

    verify(reservations, never()).save(any());
    verify(events, never()).publishEvent(any());
  }

  @Test
  void book_guestHoldingTheMostAlready_isRefused_withThePhoneToCall() {
    when(reservations.countComing(eq(location), eq(NOW), any(), any())).thenReturn(5L);

    assertThatThrownBy(() -> service.book(booking(SIX, 2), Optional.empty(), "key"))
        .hasMessageContaining("+12175550100")
        .extracting(e -> ((DomainException) e).code())
        .isEqualTo(ReservationErrorCode.TOO_MANY_OPEN_RESERVATIONS);
    verify(reservations, never()).save(any());
  }

  @Test
  void cancelByLink_freesTheBookingOnce() {
    Reservation reservation = linked(HALF_PAST_SIX);

    assertThat(service.byLink(LINK_PARAM).cancellable()).isTrue();
    Detail cancelled = service.cancelByLink(LINK_PARAM);

    assertThat(reservation.getStatus()).isEqualTo(ReservationStatus.CANCELLED);
    assertThat(cancelled.cancellable()).isFalse();
    assertThat(service.cancelByLink(LINK_PARAM)).isEqualTo(cancelled);
    // The guest knows; the location hears once.
    verify(events).publishEvent(new ReservationCancelled(reservation.getId(), false, true));
  }

  @Test
  void cancelByLink_onceThePartysTimeHasCome_isRefused() {
    linked(NOW);

    refusedWith(
        ReservationErrorCode.RESERVATION_NOT_CANCELLABLE, () -> service.cancelByLink(LINK_PARAM));
  }

  @Test
  void byLink_unknownOrLongPast_isNotFound() {
    refusedWith(PlatformErrorCode.NOT_FOUND, () -> service.byLink("other"));

    linked(NOW.minus(GuestReservations.LINK_VALIDITY).minus(Duration.ofMinutes(90)));
    refusedWith(PlatformErrorCode.NOT_FOUND, () -> service.byLink(LINK_PARAM));
  }

  @Test
  void byLink_atArchivedLocation_stillOpens() {
    linked(HALF_PAST_SIX);
    when(locations.find(location)).thenReturn(Optional.empty());

    assertThat(service.byLink(LINK_PARAM).locationName()).isEmpty();
  }

  @Test
  void contactDetails_stayOutOfLogs() {
    assertThat(booking(SIX, 2).toString())
        .doesNotContain(ANA.email().orElseThrow())
        .doesNotContain(ANA.phone());
    assertThat(ANA.toString()).doesNotContain(ANA.email().orElseThrow());
  }

  private void settings(boolean enabled) {
    ReservationSettings stored = new ReservationSettings(location);
    stored.change(
        new BookingRules(enabled, 30, 90, 2, 6, 10, 60, 14),
        List.of(new SeatingHours(DayOfWeek.FRIDAY, LocalTime.of(18, 0), LocalTime.of(0, 30))),
        true);
    when(settings.findByLocationId(location)).thenReturn(Optional.of(stored));
    when(settings.findLockedByLocationId(location)).thenReturn(Optional.of(stored));
  }

  private void booked(Stay stay) {
    when(reservations.findStays(eq(location), eq(ReservationStatus.HOLDING_SEATS), any(), any()))
        .thenReturn(List.of(stay));
  }

  private Reservation linked(Instant startsAt) {
    Reservation reservation =
        reservations.save(
            new Reservation(
                location,
                Optional.empty(),
                new Stay(startsAt, startsAt.plus(Duration.ofMinutes(90)), 2),
                ANA));
    when(links.findByTokenHash(OpaqueTokens.hash(LINK_PARAM)))
        .thenReturn(
            Optional.of(new ReservationLink(reservation.getId(), OpaqueTokens.hash(LINK_PARAM))));
    return reservation;
  }

  private Booking booking(Instant startsAt, int partySize) {
    return new Booking(
        location,
        startsAt,
        partySize,
        ANA.name(),
        ANA.email().orElseThrow(),
        ANA.phone(),
        ANA.note());
  }

  private static void refusedWith(ErrorCode code, ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            DomainException.class, refused -> assertThat(refused.code()).isEqualTo(code));
  }
}
