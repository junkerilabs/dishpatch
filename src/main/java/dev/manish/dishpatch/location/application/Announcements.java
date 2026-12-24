package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.Announcement;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.LocationErrorCode;
import dev.manish.dishpatch.location.infrastructure.AnnouncementRepository;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.media.ImageUploads;
import dev.manish.dishpatch.shared.media.StoredImage;
import dev.manish.dishpatch.shared.security.AuditEvent;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;

/**
 * Location announcements: staff write them, and the storefront reads the ones showing now (KAN-78).
 * Every staff change is written to the audit log.
 */
public class Announcements {

  private static final String TARGET = "announcement";

  private final AnnouncementRepository announcements;
  private final LocationRepository locations;
  private final ImageUploads uploads;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  /**
   * Creates the use cases.
   *
   * @param announcements the announcement table
   * @param locations the location table
   * @param uploads deletes pictures no announcement shows any more
   * @param events publishes audit events
   * @param clock the source of the current time
   */
  public Announcements(
      AnnouncementRepository announcements,
      LocationRepository locations,
      ImageUploads uploads,
      ApplicationEventPublisher events,
      Clock clock) {
    this.announcements = announcements;
    this.locations = locations;
    this.uploads = uploads;
    this.events = events;
    this.clock = clock;
  }

  /**
   * Every announcement of a location, shown or not, for staff.
   *
   * @param locationId the location
   * @return the announcements, highest priority first
   */
  @Transactional(readOnly = true)
  public List<Announcement> list(UUID locationId) {
    requireLocation(locationId);
    return announcements.findByLocationIdOrderByPriorityDescCreatedAtDesc(locationId);
  }

  /**
   * The announcements a location shows now, for the storefront.
   *
   * @param locationId the location
   * @return the announcements, highest priority first
   */
  @Transactional(readOnly = true)
  public List<Announcement> showing(UUID locationId) {
    ZoneId zone = requireLocation(locationId).getTimeZone();
    Instant now = clock.instant();
    return announcements.findShownAt(locationId, now).stream()
        .filter(announcement -> announcement.getContent().showsAt(now, zone))
        .toList();
  }

  /**
   * Adds an announcement. The location's row is locked before the count, so two adds at once cannot
   * both pass the limit.
   *
   * @param locationId the location
   * @param content what it says and when it shows
   * @return the new announcement
   * @throws DomainException with {@code ANNOUNCEMENT_LIMIT_REACHED} when the location has the most
   *     it may
   */
  @Transactional
  public Announcement create(UUID locationId, Announcement.Content content) {
    if (locations.findLockedById(locationId).isEmpty()) {
      throw noLocation(locationId);
    }
    if (announcements.countByLocationId(locationId) >= Announcement.MAX_PER_LOCATION) {
      throw new DomainException(
          LocationErrorCode.ANNOUNCEMENT_LIMIT_REACHED,
          "A location may have %d announcements".formatted(Announcement.MAX_PER_LOCATION));
    }
    Announcement saved = announcements.saveAndFlush(new Announcement(locationId, content));
    audit("ANNOUNCEMENT_CREATED", saved.getId());
    return saved;
  }

  /**
   * Replaces an announcement.
   *
   * @param locationId the location
   * @param id the announcement
   * @param precondition the version the caller read
   * @param content what it says and when it shows
   * @return the announcement after the change
   */
  @Transactional
  public Announcement update(
      UUID locationId, UUID id, IfMatch precondition, Announcement.Content content) {
    Announcement announcement = load(locationId, id);
    precondition.check(announcement.getVersion());
    announcement.change(content).ifPresent(uploads::scheduleDelete);
    Announcement saved = announcements.saveAndFlush(announcement);
    audit("ANNOUNCEMENT_UPDATED", id);
    return saved;
  }

  /**
   * Checks that a location has an announcement, before a picture for it is signed or read.
   *
   * @param locationId the location
   * @param id the announcement
   */
  @Transactional(readOnly = true)
  public void requireAnnouncement(UUID locationId, UUID id) {
    load(locationId, id);
  }

  /**
   * Shows a checked upload on an announcement.
   *
   * @param locationId the location
   * @param id the announcement
   * @param precondition the version the caller read
   * @param image the checked upload
   * @return the announcement after the change
   */
  @Transactional
  public Announcement showUpload(
      UUID locationId, UUID id, IfMatch precondition, StoredImage image) {
    Announcement announcement = load(locationId, id);
    precondition.check(announcement.getVersion());
    announcement.showUpload(image).ifPresent(uploads::scheduleDelete);
    Announcement saved = announcements.saveAndFlush(announcement);
    audit("ANNOUNCEMENT_IMAGE_CHANGED", id);
    return saved;
  }

  /**
   * Removes an announcement.
   *
   * @param locationId the location
   * @param id the announcement
   * @param precondition the version the caller read
   */
  @Transactional
  public void delete(UUID locationId, UUID id, IfMatch precondition) {
    Announcement announcement = load(locationId, id);
    precondition.check(announcement.getVersion());
    announcement.getUploadedImage().ifPresent(uploads::scheduleDelete);
    announcements.delete(announcement);
    audit("ANNOUNCEMENT_DELETED", id);
  }

  private Location requireLocation(UUID id) {
    return locations.findById(id).orElseThrow(() -> noLocation(id));
  }

  private static DomainException noLocation(UUID id) {
    return new DomainException(PlatformErrorCode.NOT_FOUND, "No location %s".formatted(id));
  }

  private Announcement load(UUID locationId, UUID id) {
    return announcements
        .findByIdAndLocationId(id, locationId)
        .orElseThrow(() ->
            new DomainException(PlatformErrorCode.NOT_FOUND, "No announcement %s".formatted(id)));
  }

  private void audit(String action, UUID id) {
    events.publishEvent(
        new AuditEvent(action, AuditEvent.Outcome.SUCCESS, null, TARGET, id.toString()));
  }
}
