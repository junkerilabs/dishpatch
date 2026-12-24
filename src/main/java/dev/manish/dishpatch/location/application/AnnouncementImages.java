package dev.manish.dishpatch.location.application;

import dev.manish.dishpatch.location.domain.Announcement;
import dev.manish.dishpatch.shared.media.ImageUploadRequest;
import dev.manish.dishpatch.shared.media.ImageUploads;
import dev.manish.dishpatch.shared.media.UploadTicket;
import dev.manish.dishpatch.shared.web.IfMatch;
import java.util.UUID;

/**
 * An announcement's uploaded picture (KAN-317). The upload is checked before the change's
 * transaction starts, so no database connection waits on the picture store.
 */
public class AnnouncementImages {

  private final Announcements announcements;
  private final ImageUploads uploads;

  /**
   * Creates the use cases.
   *
   * @param announcements the announcement use cases
   * @param uploads signs and checks uploads
   */
  public AnnouncementImages(Announcements announcements, ImageUploads uploads) {
    this.announcements = announcements;
    this.uploads = uploads;
  }

  /**
   * Signs one picture upload for an announcement.
   *
   * @param locationId the location
   * @param id the announcement
   * @param file the file's type and size
   * @return the signed upload
   */
  public UploadTicket ticket(UUID locationId, UUID id, ImageUploadRequest file) {
    announcements.requireAnnouncement(locationId, id);
    return uploads.ticket(purpose(id), file);
  }

  /**
   * Shows an uploaded picture on an announcement, after checking the upload.
   *
   * @param locationId the location
   * @param id the announcement
   * @param precondition the version the caller read
   * @param publicId the upload's id
   * @return the announcement after the change
   */
  public Announcement attach(UUID locationId, UUID id, IfMatch precondition, String publicId) {
    announcements.requireAnnouncement(locationId, id);
    return announcements.showUpload(
        locationId, id, precondition, uploads.confirm(purpose(id), publicId));
  }

  private static String purpose(UUID id) {
    return "announcements/%s".formatted(id);
  }
}
