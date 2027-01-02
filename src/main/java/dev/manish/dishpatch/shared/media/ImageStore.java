package dev.manish.dishpatch.shared.media;

import java.util.Optional;

/** Where uploaded pictures live; an S3-compatible bucket in production, a fake in tests. */
public interface ImageStore {

  /**
   * Signs one direct upload.
   *
   * @param publicId the id the picture gets
   * @param format the only format the upload may declare
   * @param bytes the exact size of the upload
   * @return the signed upload
   */
  UploadTicket sign(String publicId, ImageFormat format, long bytes);

  /**
   * Reads an uploaded picture's type and size from the file itself.
   *
   * @param publicId the picture's id
   * @return the picture, or empty when there is none
   */
  Optional<StoredImage> find(String publicId);

  /**
   * Takes out of an uploaded picture what it says about where, when and with what it was taken.
   *
   * @param image the picture, as {@link #find} described it
   * @return the picture as it is stored now, or empty when its file is damaged or gone
   */
  Optional<StoredImage> removeMetadata(StoredImage image);

  /**
   * Deletes a picture; one that is already gone counts as deleted.
   *
   * @param publicId the picture's id
   */
  void delete(String publicId);
}
