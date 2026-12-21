package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.media.ImageUploads;
import dev.manish.dishpatch.shared.media.StoredImage;
import dev.manish.dishpatch.shared.media.UploadTicket;
import dev.manish.dishpatch.shared.security.AuditEvent;
import java.util.UUID;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;

/**
 * A location's photo (KAN-82): staff upload it straight to the image store, then attach it here.
 * The photo it replaces is deleted once the change commits.
 */
public class LocationImages {

  private static final String TARGET = "location";

  private final LocationRepository locations;
  private final ImageUploads uploads;
  private final ApplicationEventPublisher events;

  /**
   * Creates the use cases.
   *
   * @param locations the location table
   * @param uploads signs, checks and deletes uploads
   * @param events publishes audit events
   */
  public LocationImages(
      LocationRepository locations, ImageUploads uploads, ApplicationEventPublisher events) {
    this.locations = locations;
    this.uploads = uploads;
    this.events = events;
  }

  /**
   * Signs one photo upload for a location.
   *
   * @param id the location
   * @return the signed upload parameters
   */
  @Transactional(readOnly = true)
  public UploadTicket ticket(UUID id) {
    load(id);
    return uploads.ticket(purpose(id));
  }

  /**
   * Shows an uploaded photo on a location, after checking the upload.
   *
   * @param id the location
   * @param publicId the id the image store gave the upload
   * @return the location after the change
   */
  @Transactional
  @CacheEvict(
      cacheNames = {PublicLocationCache.LOCATIONS, PublicLocationCache.PAGES},
      allEntries = true)
  public AdminLocation attach(UUID id, String publicId) {
    Location location = load(id);
    StoredImage image = uploads.confirm(purpose(id), publicId);
    location.changeImage(image.publicId(), image.url()).ifPresent(uploads::scheduleDelete);
    Location saved = locations.saveAndFlush(location);
    audit("LOCATION_IMAGE_CHANGED", id);
    return AdminLocation.of(saved);
  }

  /**
   * Removes a location's photo and deletes it from the image store.
   *
   * @param id the location
   * @return the location after the change
   */
  @Transactional
  @CacheEvict(
      cacheNames = {PublicLocationCache.LOCATIONS, PublicLocationCache.PAGES},
      allEntries = true)
  public AdminLocation remove(UUID id) {
    Location location = load(id);
    location.removeImage().ifPresent(uploads::scheduleDelete);
    Location saved = locations.saveAndFlush(location);
    audit("LOCATION_IMAGE_REMOVED", id);
    return AdminLocation.of(saved);
  }

  private static String purpose(UUID id) {
    return "locations/%s".formatted(id);
  }

  private Location load(UUID id) {
    return locations
        .findById(id)
        .orElseThrow(
            () -> new DomainException(PlatformErrorCode.NOT_FOUND, "No location %s".formatted(id)));
  }

  private void audit(String action, UUID id) {
    events.publishEvent(
        new AuditEvent(action, AuditEvent.Outcome.SUCCESS, null, TARGET, id.toString()));
  }
}
