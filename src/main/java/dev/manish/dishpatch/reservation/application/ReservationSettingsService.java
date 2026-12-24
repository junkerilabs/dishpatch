package dev.manish.dishpatch.reservation.application;

import dev.manish.dishpatch.location.LocationProfiles;
import dev.manish.dishpatch.reservation.domain.BookingRules;
import dev.manish.dishpatch.reservation.domain.ReservationBlock;
import dev.manish.dishpatch.reservation.domain.ReservationErrorCode;
import dev.manish.dishpatch.reservation.domain.ReservationSettings;
import dev.manish.dishpatch.reservation.domain.SeatingHours;
import dev.manish.dishpatch.reservation.infrastructure.ReservationBlockRepository;
import dev.manish.dishpatch.reservation.infrastructure.ReservationSettingsRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.persistence.UniqueConstraints;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * When a location takes reservations, how many guests it seats at once and the times it blocks
 * (KAN-299). Its owner and its managers change them, and every change is in the audit log.
 */
@Service
public class ReservationSettingsService {

  private final ReservationSettingsRepository settings;
  private final ReservationBlockRepository blocks;
  private final LocationProfiles locations;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the service.
   *
   * @param settings the locations' settings
   * @param blocks the times they block
   * @param locations tells whether a location exists and its time zone
   * @param events publishes audit events
   * @param clock the source of the current time
   */
  ReservationSettingsService(
      ReservationSettingsRepository settings,
      ReservationBlockRepository blocks,
      LocationProfiles locations,
      ApplicationEventPublisher events,
      Clock clock) {
    this.settings = settings;
    this.blocks = blocks;
    this.locations = locations;
    this.events = events;
    this.clock = clock;
  }

  /**
   * A location's settings.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location
   * @return the settings; for a location that never set any, the defaults as version 0
   * @throws DomainException with {@link PlatformErrorCode#NOT_FOUND} for an unknown location, or
   *     with {@link
   *     dev.manish.dishpatch.shared.security.LocationScopeErrorCode#LOCATION_NOT_ASSIGNED} for a
   *     manager of another location
   */
  @Transactional(readOnly = true)
  public Versioned read(StaffMember staff, UUID locationId) {
    ZoneId zone = requireLocation(staff, locationId);
    return settings
        .findByLocationId(locationId)
        .map(stored -> versioned(stored, zone))
        .orElse(new Versioned(BookingRules.DEFAULT, List.of(), true, zone, 0));
  }

  /**
   * Replaces a location's settings.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location
   * @param precondition the version the caller last read
   * @param rules what the location accepts
   * @param hours when it seats booked parties
   * @param bookingEmails whether it is emailed when a guest books or cancels online
   * @return the settings with their new version
   * @throws DomainException as {@link #read} does, or with {@link
   *     PlatformErrorCode#PRECONDITION_FAILED} when the settings changed since the caller read them
   */
  @Transactional
  public Versioned change(
      StaffMember staff,
      UUID locationId,
      IfMatch precondition,
      BookingRules rules,
      List<SeatingHours> hours,
      boolean bookingEmails) {
    final ZoneId zone = requireLocation(staff, locationId);
    Optional<ReservationSettings> stored = settings.findByLocationId(locationId);
    precondition.check(stored.map(ReservationSettingsService::tagVersion).orElse(0L));
    ReservationSettings changed = stored.orElseGet(() -> new ReservationSettings(locationId));
    changed.change(rules, hours, bookingEmails);
    // Two first writes at once both find no row; the unique constraint lets one win.
    ReservationSettings saved =
        UniqueConstraints.save(
            () -> settings.saveAndFlush(changed),
            "uq_reservation_settings_tenant_id_location_id",
            () ->
                new DomainException(
                    PlatformErrorCode.STALE_VERSION,
                    "Another request changed these settings. Read them again."));
    audit("RESERVATION_SETTINGS_CHANGED", "location", locationId);
    return versioned(saved, zone);
  }

  /**
   * Pages the times a location blocks that are not over yet.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location
   * @param pageable the page and sort
   * @return one page of blocks
   * @throws DomainException as {@link #read} does
   */
  @Transactional(readOnly = true)
  public Page<BlockedTime> blocks(StaffMember staff, UUID locationId, Pageable pageable) {
    ZoneId zone = requireLocation(staff, locationId);
    return blocks
        .findByLocationIdAndEndsAtAfter(locationId, clock.instant(), pageable)
        .map(block -> BlockedTime.of(block, zone));
  }

  /**
   * Blocks a stretch of time. Bookings already made for it stay; staff decide what to do with them.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location
   * @param from the first local time blocked
   * @param to the first local time bookable again
   * @param reason why, for staff, or empty
   * @return the block
   * @throws DomainException as {@link #read} does, or with {@link
   *     ReservationErrorCode#INVALID_RESERVATION_BLOCK} when it ends before it starts or is over
   */
  @Transactional
  public BlockedTime block(
      StaffMember staff,
      UUID locationId,
      LocalDateTime from,
      LocalDateTime to,
      Optional<String> reason) {
    ZoneId zone = requireLocation(staff, locationId);
    Instant startsAt = from.atZone(zone).toInstant();
    Instant endsAt = to.atZone(zone).toInstant();
    if (!endsAt.isAfter(startsAt) || !endsAt.isAfter(clock.instant())) {
      throw new DomainException(
          ReservationErrorCode.INVALID_RESERVATION_BLOCK,
          "Blocked time must end after it starts and after now");
    }
    ReservationBlock saved =
        blocks.save(new ReservationBlock(locationId, startsAt, endsAt, reason));
    audit("RESERVATION_BLOCK_ADDED", "reservation_block", saved.getId());
    return BlockedTime.of(saved, zone);
  }

  /**
   * Removes a block, so its time can be booked again.
   *
   * @param staff the signed-in owner or manager
   * @param locationId the location
   * @param blockId the block
   * @throws DomainException as {@link #read} does, or with {@link PlatformErrorCode#NOT_FOUND} when
   *     the location has no such block
   */
  @Transactional
  public void unblock(StaffMember staff, UUID locationId, UUID blockId) {
    requireLocation(staff, locationId);
    ReservationBlock block =
        blocks
            .findByIdAndLocationId(blockId, locationId)
            .orElseThrow(
                () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such blocked time"));
    blocks.delete(block);
    audit("RESERVATION_BLOCK_REMOVED", "reservation_block", blockId);
  }

  private ZoneId requireLocation(StaffMember staff, UUID locationId) {
    staff.requireWorksAt(locationId);
    return locations
        .find(locationId)
        .orElseThrow(() -> new DomainException(PlatformErrorCode.NOT_FOUND, "No such location"))
        .timeZone();
  }

  // The defaults read as version 0, so a stored row counts from 1 and the two never share a tag.
  private static long tagVersion(ReservationSettings stored) {
    return stored.getVersion() + 1;
  }

  private static Versioned versioned(ReservationSettings stored, ZoneId zone) {
    return new Versioned(
        stored.getRules(),
        stored.getHours(),
        stored.sendsBookingEmails(),
        zone,
        tagVersion(stored));
  }

  private void audit(String action, String targetType, UUID targetId) {
    events.publishEvent(
        new AuditEvent(action, AuditEvent.Outcome.SUCCESS, null, targetType, targetId.toString()));
  }

  /**
   * A location's settings with their version.
   *
   * @param rules what the location accepts
   * @param hours when it seats booked parties
   * @param bookingEmails whether it is emailed when a guest books or cancels online
   * @param zone the zone the hours are in
   * @param version the version, for a conditional change
   */
  public record Versioned(
      BookingRules rules,
      List<SeatingHours> hours,
      boolean bookingEmails,
      ZoneId zone,
      long version) {}

  /**
   * A block in the location's own time.
   *
   * @param id the block
   * @param from the first local time blocked
   * @param to the first local time bookable again
   * @param zone the zone the times are in
   * @param reason why, for staff, or empty
   */
  public record BlockedTime(
      UUID id, LocalDateTime from, LocalDateTime to, ZoneId zone, Optional<String> reason) {

    static BlockedTime of(ReservationBlock block, ZoneId zone) {
      return new BlockedTime(
          block.getId(),
          LocalDateTime.ofInstant(block.getStartsAt(), zone),
          LocalDateTime.ofInstant(block.getEndsAt(), zone),
          zone,
          block.getReason());
    }
  }
}
