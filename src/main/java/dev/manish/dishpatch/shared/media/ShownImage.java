package dev.manish.dishpatch.shared.media;

import jakarta.persistence.Embeddable;
import java.util.Objects;
import java.util.Optional;

/**
 * The picture a record shows: one uploaded here, which is deleted once the record stops showing it,
 * or one at a web address, which is not ours to delete.
 *
 * @param url the {@code https} address, or {@code null} when the record shows no picture
 * @param publicId the uploaded picture's id, or {@code null} for a web address
 */
@Embeddable
public record ShownImage(String url, String publicId) {

  /**
   * No picture.
   *
   * @return a value with no address and no id
   */
  public static ShownImage none() {
    return new ShownImage(null, null);
  }

  /**
   * An uploaded picture, once it is checked.
   *
   * @param image the picture
   * @return the picture to show
   */
  public static ShownImage of(StoredImage image) {
    return new ShownImage(image.url(), image.publicId());
  }

  /**
   * The picture after a caller sent an address. Sending back the address of an uploaded picture
   * keeps the upload, so saving a form does not lose track of it.
   *
   * @param newUrl the address, or {@code null} to show no picture
   * @return the picture to show
   */
  public ShownImage at(String newUrl) {
    return Objects.equals(url, newUrl) ? this : new ShownImage(newUrl, null);
  }

  /**
   * The upload to delete when a record shows another picture instead of this one.
   *
   * @param next the picture it shows from now on
   * @return the upload's id, or empty when this is no upload or still shows
   */
  public Optional<String> uploadReplacedBy(ShownImage next) {
    return Optional.ofNullable(publicId).filter(id -> !id.equals(next.publicId));
  }
}
