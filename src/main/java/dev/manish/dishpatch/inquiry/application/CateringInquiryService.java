package dev.manish.dishpatch.inquiry.application;

import dev.manish.dishpatch.inquiry.CateringInquiries;
import dev.manish.dishpatch.inquiry.CateringInquiryReceived;
import dev.manish.dishpatch.inquiry.CateringInquiryView;
import dev.manish.dishpatch.inquiry.CateringInquiryView.Contact;
import dev.manish.dishpatch.inquiry.CateringInquiryView.Event;
import dev.manish.dishpatch.inquiry.Handover;
import dev.manish.dishpatch.inquiry.InquiryStatus;
import dev.manish.dishpatch.inquiry.domain.CateringInquiry;
import dev.manish.dishpatch.inquiry.domain.InquiryErrorCode;
import dev.manish.dishpatch.inquiry.infrastructure.CateringInquiryRepository;
import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.location.LocationProfiles.LocationProfile;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Guests ask a location to cater an event, and its staff follow the inquiries up (KAN-300). Quotes
 * and payment happen outside the application.
 */
@Service
public class CateringInquiryService implements CateringInquiries {

  /** The furthest ahead an event may be, which catches a mistyped year. */
  static final Duration FURTHEST = Duration.ofDays(730);

  private final CateringInquiryRepository inquiries;
  private final LocationProfiles locations;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param inquiries the inquiries
   * @param locations tells whether a location takes inquiries, and its time zone
   * @param events publishes new inquiries and audit events
   * @param clock the source of the current time
   */
  CateringInquiryService(
      CateringInquiryRepository inquiries,
      LocationProfiles locations,
      ApplicationEventPublisher events,
      Clock clock) {
    this.inquiries = inquiries;
    this.locations = locations;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Takes an inquiry. The guest and the location are emailed.
   *
   * @param locationId the location asked
   * @param request what the guest asks for
   * @param contact who asks
   * @return the inquiry
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} for an unknown location,
   *     {@link InquiryErrorCode#CATERING_INQUIRIES_OFF} when it takes none, or {@link
   *     InquiryErrorCode#INVALID_EVENT_TIME}
   */
  @Transactional
  public CateringInquiryView send(UUID locationId, Request request, Contact contact) {
    LocationProfile location = location(locationId);
    if (!locations.takesCateringInquiries(locationId)) {
      throw new DomainException(
          InquiryErrorCode.CATERING_INQUIRIES_OFF,
          "%s takes no catering inquiries online. Call %s."
              .formatted(location.name(), location.phone()));
    }
    Instant now = clock.instant();
    Instant at = request.time().atZone(location.timeZone()).toInstant();
    if (!at.isAfter(now) || at.isAfter(now.plus(FURTHEST))) {
      throw new DomainException(
          InquiryErrorCode.INVALID_EVENT_TIME,
          "The event must be ahead and at most two years away");
    }
    CateringInquiry saved =
        inquiries.save(
            new CateringInquiry(
                locationId,
                new Event(at, request.guests(), request.handover(), request.message()),
                contact,
                now));
    events.publishEvent(new CateringInquiryReceived(saved.getId()));
    return view(saved);
  }

  /**
   * Pages a location's inquiries.
   *
   * @param staff the signed-in staff member
   * @param locationId the location
   * @param status only this status, or empty for all
   * @param pageable the page and sort
   * @return one page of inquiries
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} for an unknown location, or
   *     with {@link
   *     dev.manish.dishpatch.shared.security.LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} for
   *     staff of another location
   */
  @Transactional(readOnly = true)
  public Page<Entry> page(
      StaffMember staff, UUID locationId, Optional<InquiryStatus> status, Pageable pageable) {
    ZoneId zone = requireLocation(staff, locationId);
    return status
        .map(only -> inquiries.findByLocationIdAndStatus(locationId, only, pageable))
        .orElseGet(() -> inquiries.findByLocationId(locationId, pageable))
        .map(inquiry -> entry(inquiry, zone));
  }

  /**
   * One inquiry.
   *
   * @param staff the signed-in staff member
   * @param locationId the location
   * @param inquiryId the inquiry
   * @return the inquiry
   * @throws DomainException as {@link #page} does, or with {@link PlatformErrorCode#NOT_FOUND} when
   *     the location has no such inquiry
   */
  @Transactional(readOnly = true)
  public Entry read(StaffMember staff, UUID locationId, UUID inquiryId) {
    ZoneId zone = requireLocation(staff, locationId);
    return entry(inquiry(locationId, inquiryId), zone);
  }

  /**
   * Notes how far staff got with an inquiry.
   *
   * @param staff the signed-in staff member
   * @param locationId the location
   * @param inquiryId the inquiry
   * @param precondition the version the caller last read
   * @param status the status
   * @return the inquiry with its new version
   * @throws DomainException as {@link #read} does, or with {@link
   *     PlatformErrorCode#PRECONDITION_FAILED} when the inquiry changed since the caller read it
   */
  @Transactional
  public Entry mark(
      StaffMember staff,
      UUID locationId,
      UUID inquiryId,
      IfMatch precondition,
      InquiryStatus status) {
    final ZoneId zone = requireLocation(staff, locationId);
    CateringInquiry inquiry = inquiry(locationId, inquiryId);
    precondition.check(inquiry.getVersion());
    if (inquiry.getStatus() != status) {
      inquiry.mark(status);
      inquiries.flush();
      events.publishEvent(
          new AuditEvent(
              "CATERING_INQUIRY_%s".formatted(status),
              AuditEvent.Outcome.SUCCESS,
              null,
              "catering_inquiry",
              inquiryId.toString()));
    }
    return entry(inquiry, zone);
  }

  @Override
  @Transactional(readOnly = true)
  public Optional<CateringInquiryView> find(UUID inquiryId) {
    return inquiries.findById(inquiryId).map(CateringInquiryService::view);
  }

  private CateringInquiry inquiry(UUID locationId, UUID inquiryId) {
    return inquiries
        .findByIdAndLocationId(inquiryId, locationId)
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such inquiry"));
  }

  private ZoneId requireLocation(StaffMember staff, UUID locationId) {
    staff.requireWorksAt(locationId);
    return location(locationId).timeZone();
  }

  private LocationProfile location(UUID locationId) {
    return locations
        .find(locationId)
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such location"));
  }

  private static Entry entry(CateringInquiry inquiry, ZoneId zone) {
    return new Entry(view(inquiry), zone, inquiry.getVersion());
  }

  private static CateringInquiryView view(CateringInquiry inquiry) {
    return new CateringInquiryView(
        inquiry.getId(),
        inquiry.getLocationId(),
        inquiry.getStatus(),
        inquiry.getReceivedAt(),
        inquiry.getEvent(),
        inquiry.getContact());
  }

  /**
   * What a guest asks for.
   *
   * @param time when the event is, on the location's clock
   * @param guests how many people it is for
   * @param handover whether the food is collected or delivered
   * @param message what the guest wants, in their own words
   */
  public record Request(LocalDateTime time, int guests, Handover handover, String message) {}

  /**
   * An inquiry in the staff list.
   *
   * @param inquiry the inquiry
   * @param zone the location's time zone
   * @param version the version, for a conditional change
   */
  public record Entry(CateringInquiryView inquiry, ZoneId zone, long version) {}
}
