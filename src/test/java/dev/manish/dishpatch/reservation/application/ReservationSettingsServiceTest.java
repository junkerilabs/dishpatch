package dev.manish.dishpatch.reservation.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.reservation.application.ReservationSettingsService.BlockedTime;
import dev.manish.dishpatch.reservation.application.ReservationSettingsService.Versioned;
import dev.manish.dishpatch.reservation.domain.BookingRules;
import dev.manish.dishpatch.reservation.domain.ReservationBlock;
import dev.manish.dishpatch.reservation.domain.ReservationErrorCode;
import dev.manish.dishpatch.reservation.domain.SeatingHours;
import dev.manish.dishpatch.reservation.infrastructure.ReservationBlockRepository;
import dev.manish.dishpatch.reservation.infrastructure.ReservationSettingsRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.LocationScopeErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

class ReservationSettingsServiceTest {

  private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");
  private static final Instant NOW = Instant.parse("2027-03-10T18:00:00Z");
  private static final BookingRules OPEN = new BookingRules(true, 30, 90, 1, 8, 40, 60, 14);
  private static final List<SeatingHours> FRIDAY =
      List.of(new SeatingHours(DayOfWeek.FRIDAY, LocalTime.of(17, 0), LocalTime.of(21, 0)));

  private final UUID location = UUID.randomUUID();
  private final StaffMember owner = StaffMember.owner(UUID.randomUUID());
  private final ReservationSettingsRepository settings = mock(ReservationSettingsRepository.class);
  private final ReservationBlockRepository blocks = mock(ReservationBlockRepository.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final ReservationSettingsService service =
      new ReservationSettingsService(
          settings, blocks, locations, events, Clock.fixed(NOW, ZoneOffset.UTC));

  @BeforeEach
  void locationIsInChicago() {
    LocationProfile profile = mock(LocationProfile.class);
    when(profile.timeZone()).thenReturn(CHICAGO);
    when(locations.find(location)).thenReturn(Optional.of(profile));
    when(settings.findByLocationId(location)).thenReturn(Optional.empty());
  }

  @Test
  void read_locationWithoutSettings_givesTheDefaultsAsVersionZero() {
    assertThat(service.read(owner, location))
        .isEqualTo(new Versioned(BookingRules.DEFAULT, List.of(), true, CHICAGO, 0));
  }

  @Test
  void change_firstSettings_areSaved_countFromOne_andAreAudited() {
    when(settings.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));

    assertThat(service.change(owner, location, ifMatch(0), OPEN, FRIDAY, true))
        .isEqualTo(new Versioned(OPEN, FRIDAY, true, CHICAGO, 1));
    verify(events)
        .publishEvent(
            new AuditEvent(
                "RESERVATION_SETTINGS_CHANGED",
                AuditEvent.Outcome.SUCCESS,
                null,
                "location",
                location.toString()));
  }

  @Test
  void change_withStaleVersion_orLosingRace_isRefused_andNotAudited() {
    refusedWith(
        PlatformErrorCode.PRECONDITION_FAILED,
        () -> service.change(owner, location, ifMatch(1), OPEN, FRIDAY, true));

    when(settings.saveAndFlush(any()))
        .thenThrow(
            new DataIntegrityViolationException("uq_reservation_settings_tenant_id_location_id"));
    refusedWith(
        PlatformErrorCode.STALE_VERSION,
        () -> service.change(owner, location, ifMatch(0), OPEN, FRIDAY, true));

    verifyNoInteractions(events);
  }

  @Test
  void everyAction_needsTheCallersOwnLocation_andOneThatExists() {
    StaffMember elsewhere = StaffMember.at(UUID.randomUUID(), Set.of(UUID.randomUUID()));

    refusedWith(
        LocationScopeErrorCode.LOCATION_NOT_ASSIGNED, () -> service.read(elsewhere, location));
    refusedWith(
        LocationScopeErrorCode.LOCATION_NOT_ASSIGNED,
        () -> service.unblock(elsewhere, location, UUID.randomUUID()));
    refusedWith(PlatformErrorCode.NOT_FOUND, () -> service.read(owner, UUID.randomUUID()));
  }

  @Test
  void block_readsTheTimesInTheLocationsZone_acrossTheClockChange() {
    UUID id = UUID.randomUUID();
    ArgumentCaptor<ReservationBlock> saved = ArgumentCaptor.forClass(ReservationBlock.class);
    when(blocks.save(saved.capture()))
        .thenAnswer(call -> {
          ReservationBlock block = call.getArgument(0);
          ReflectionTestUtils.setField(block, "id", id);
          return block;
        });
    LocalDateTime from = LocalDateTime.parse("2027-03-14T00:00:00");
    LocalDateTime to = LocalDateTime.parse("2027-03-15T00:00:00");

    // The clocks go forward on March 14, 2027, so this day is 23 hours long.
    assertThat(service.block(owner, location, from, to, Optional.of("Private event")))
        .isEqualTo(new BlockedTime(id, from, to, CHICAGO, Optional.of("Private event")));

    assertThat(saved.getValue().getStartsAt()).isEqualTo("2027-03-14T06:00:00Z");
    assertThat(saved.getValue().getEndsAt()).isEqualTo("2027-03-15T05:00:00Z");
  }

  @ParameterizedTest(name = "{0} to {1}")
  @CsvSource({
    "2027-03-20T12:00:00, 2027-03-20T12:00:00",
    "2027-03-20T12:00:00, 2027-03-19T12:00:00",
    // Over by now, which is noon in Chicago.
    "2027-03-10T10:00:00, 2027-03-10T12:00:00",
  })
  void block_emptyOrPastTime_isRefused(LocalDateTime from, LocalDateTime to) {
    refusedWith(
        ReservationErrorCode.INVALID_RESERVATION_BLOCK,
        () -> service.block(owner, location, from, to, Optional.empty()));
    verifyNoInteractions(blocks, events);
  }

  @Test
  void unblock_unknownBlock_isNotFound() {
    UUID unknown = UUID.randomUUID();
    when(blocks.findByIdAndLocationId(unknown, location)).thenReturn(Optional.empty());

    refusedWith(PlatformErrorCode.NOT_FOUND, () -> service.unblock(owner, location, unknown));
  }

  private static void refusedWith(ErrorCode code, ThrowingCallable call) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(code));
  }

  private static IfMatch ifMatch(long version) {
    return IfMatch.require(IfMatch.etag(version).formattedTag());
  }
}
