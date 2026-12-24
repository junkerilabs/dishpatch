package dev.manish.dishpatch.inquiry.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.manish.dishpatch.inquiry.CateringInquiryReceived;
import dev.manish.dishpatch.inquiry.CateringInquiryView;
import dev.manish.dishpatch.inquiry.CateringInquiryView.Contact;
import dev.manish.dishpatch.inquiry.CateringInquiryView.Event;
import dev.manish.dishpatch.inquiry.Handover;
import dev.manish.dishpatch.inquiry.InquiryStatus;
import dev.manish.dishpatch.inquiry.application.CateringInquiryService.Request;
import dev.manish.dishpatch.inquiry.domain.CateringInquiry;
import dev.manish.dishpatch.inquiry.domain.InquiryErrorCode;
import dev.manish.dishpatch.inquiry.infrastructure.CateringInquiryRepository;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.ErrorCode;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.LocationScopeErrorCode;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.TestData;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

class CateringInquiryServiceTest {

  private static final Instant NOW = Instant.parse("2027-03-08T18:00:00Z");
  private static final Contact ANA = new Contact("Ana", TestData.email(), "+12175550123");
  private static final Request WEDDING =
      new Request(
          LocalDateTime.parse("2027-06-12T12:00:00"), 120, Handover.DELIVERY, "A taco bar.");

  private final UUID location = UUID.randomUUID();
  private final StaffMember staff = StaffMember.at(UUID.randomUUID(), Set.of(location));
  private final CateringInquiryRepository inquiries = mock(CateringInquiryRepository.class);
  private final LocationProfiles locations = mock(LocationProfiles.class);
  private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
  private final CateringInquiryService service =
      new CateringInquiryService(inquiries, locations, events, Clock.fixed(NOW, ZoneOffset.UTC));

  @BeforeEach
  void locationInChicagoTakesInquiries() {
    LocationProfile profile = mock(LocationProfile.class);
    when(profile.name()).thenReturn("Downtown");
    when(profile.phone()).thenReturn("+12175550100");
    when(profile.timeZone()).thenReturn(ZoneId.of("America/Chicago"));
    when(locations.find(location)).thenReturn(Optional.of(profile));
    when(locations.takesCateringInquiries(location)).thenReturn(true);
    when(inquiries.save(any()))
        .thenAnswer(call -> {
          CateringInquiry saved = call.getArgument(0);
          ReflectionTestUtils.setField(saved, "id", UUID.randomUUID());
          when(inquiries.findByIdAndLocationId(saved.getId(), location))
              .thenReturn(Optional.of(saved));
          return saved;
        });
  }

  @Test
  void send_keepsTheEventInTheLocationsTime_asNew_andTellsTheOthers() {
    CateringInquiryView sent = service.send(location, WEDDING, ANA);

    assertThat(sent.status()).isEqualTo(InquiryStatus.NEW);
    assertThat(sent.receivedAt()).isEqualTo(NOW);
    assertThat(sent.contact()).isEqualTo(ANA);
    assertThat(sent.event())
        .isEqualTo(
            new Event(
                Instant.parse("2027-06-12T17:00:00Z"), 120, Handover.DELIVERY, "A taco bar."));
    verify(events).publishEvent(new CateringInquiryReceived(sent.id()));
  }

  @Test
  void send_toLocationThatTakesNone_isRefusedWithThePhone() {
    when(locations.takesCateringInquiries(location)).thenReturn(false);

    refusedWith(
        InquiryErrorCode.CATERING_INQUIRIES_OFF, () -> service.send(location, WEDDING, ANA));
    assertThatThrownBy(() -> service.send(location, WEDDING, ANA))
        .hasMessageContaining("+12175550100");
    refusedWith(PlatformErrorCode.NOT_FOUND, () -> service.send(UUID.randomUUID(), WEDDING, ANA));
    verify(inquiries, never()).save(any());
  }

  // Now is noon in Chicago; the last one is a day past two years.
  @ParameterizedTest
  @ValueSource(strings = {"2027-03-08T12:00:00", "2026-06-12T12:00:00", "2029-03-08T12:00:00"})
  void send_eventThatIsOverOrTooFarAhead_isRefused(String time) {
    Request request = new Request(LocalDateTime.parse(time), 50, Handover.PICKUP, "Lunch");

    refusedWith(InquiryErrorCode.INVALID_EVENT_TIME, () -> service.send(location, request, ANA));
  }

  @Test
  void mark_setsAnyStatus_andAuditsOnlyRealChanges() {
    UUID id = service.send(location, WEDDING, ANA).id();

    for (InquiryStatus status : new InquiryStatus[] {InquiryStatus.LOST, InquiryStatus.NEW}) {
      assertThat(service.mark(staff, location, id, ifMatch(0), status).inquiry().status())
          .isEqualTo(status);
      service.mark(staff, location, id, ifMatch(0), status);
      verify(events)
          .publishEvent(
              new AuditEvent(
                  "CATERING_INQUIRY_%s".formatted(status),
                  AuditEvent.Outcome.SUCCESS,
                  null,
                  "catering_inquiry",
                  id.toString()));
    }
    refusedWith(
        PlatformErrorCode.PRECONDITION_FAILED,
        () -> service.mark(staff, location, id, ifMatch(3), InquiryStatus.WON));
  }

  @Test
  void staffActions_needTheCallersOwnLocation_andAnInquiryThere() {
    StaffMember elsewhere = StaffMember.at(UUID.randomUUID(), Set.of(UUID.randomUUID()));
    UUID unknown = UUID.randomUUID();

    refusedWith(
        LocationScopeErrorCode.LOCATION_NOT_ASSIGNED,
        () -> service.read(elsewhere, location, unknown));
    refusedWith(
        LocationScopeErrorCode.LOCATION_NOT_ASSIGNED,
        () -> service.mark(elsewhere, location, unknown, ifMatch(0), InquiryStatus.WON));
    refusedWith(PlatformErrorCode.NOT_FOUND, () -> service.read(staff, location, unknown));
    verifyNoInteractions(events);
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
