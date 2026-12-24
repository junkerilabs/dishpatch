package dev.manish.dishpatch.platform.application;

import dev.manish.dishpatch.shared.media.ImageUploadRequest;
import dev.manish.dishpatch.shared.media.ImageUploads;
import dev.manish.dishpatch.shared.media.UploadTicket;
import org.springframework.stereotype.Service;

/**
 * Pictures the owner uploads for the home page (KAN-311), through the shared picture uploads
 * (KAN-317). A checked picture's address goes into the draft like any other, so one picture can
 * show in several sections. A picture the design stops showing stays in the bucket, because the
 * published content may still show it; clean them up when the bucket's size matters.
 */
@Service
public class SitePictures {

  private static final String PURPOSE = "site-design";

  private final ImageUploads uploads;

  /**
   * Creates the use cases.
   *
   * @param uploads signs and checks uploads
   */
  public SitePictures(ImageUploads uploads) {
    this.uploads = uploads;
  }

  /**
   * Signs one picture upload.
   *
   * @param file the file's type and size
   * @return the signed upload
   */
  public UploadTicket ticket(ImageUploadRequest file) {
    return uploads.ticket(PURPOSE, file);
  }

  /**
   * Checks an uploaded picture.
   *
   * @param publicId the upload's id
   * @return the address to put in the draft
   */
  public String confirm(String publicId) {
    return uploads.confirm(PURPOSE, publicId).url();
  }
}
