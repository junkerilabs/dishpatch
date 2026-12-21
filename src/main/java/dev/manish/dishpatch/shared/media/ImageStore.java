package dev.manish.dishpatch.shared.media;

import java.util.List;
import java.util.Optional;

/** Where uploaded images live; Cloudinary in production, a fake in tests. */
public interface ImageStore {

  /**
   * Signs the parameters of one direct upload.
   *
   * @param folder the folder the upload must land in
   * @param formats the formats Cloudinary should accept
   * @return the signed parameters
   */
  UploadTicket sign(String folder, List<String> formats);

  /**
   * Looks up an uploaded image.
   *
   * @param publicId the image's id
   * @return the image, or empty when there is none
   */
  Optional<StoredImage> find(String publicId);

  /**
   * Deletes an image; an image that is already gone counts as deleted.
   *
   * @param publicId the image's id
   */
  void delete(String publicId);
}
