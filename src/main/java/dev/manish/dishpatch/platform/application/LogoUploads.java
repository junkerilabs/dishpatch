package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.media.ImageUploadRequest;
import dev.manish.dishpatch.shared.media.ImageUploads;
import dev.manish.dishpatch.shared.media.UploadTicket;
import dev.manish.dishpatch.shared.web.IfMatch;

/**
 * The bound tenant's uploaded logo (KAN-317). The upload is checked before the change's transaction
 * starts, so no database connection waits on the picture store.
 */
public class LogoUploads {

  private static final String PURPOSE = "logo";

  private final Storefronts storefronts;
  private final ImageUploads uploads;

  /**
   * Creates the use cases.
   *
   * @param storefronts the branding use cases
   * @param uploads signs and checks uploads
   */
  public LogoUploads(Storefronts storefronts, ImageUploads uploads) {
    this.storefronts = storefronts;
    this.uploads = uploads;
  }

  /**
   * Signs one logo upload.
   *
   * @param file the file's type and size
   * @return the signed upload
   */
  public UploadTicket ticket(ImageUploadRequest file) {
    return uploads.ticket(PURPOSE, file);
  }

  /**
   * Shows an uploaded logo, after checking the upload.
   *
   * @param precondition the version the caller read
   * @param publicId the upload's id
   * @return the tenant after the change
   */
  public Tenant attach(IfMatch precondition, String publicId) {
    return storefronts.showLogo(precondition, uploads.confirm(PURPOSE, publicId));
  }
}
