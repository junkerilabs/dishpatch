package dev.manish.dishpatch.shared.media;

import java.util.Arrays;
import java.util.Optional;

/** The picture formats an upload may have; every current browser shows all of them. */
public enum ImageFormat {

  /** A JPEG photo, what phones take. */
  JPEG("image/jpeg", "jpg"),

  /** A PNG picture, such as a logo with a clear background. */
  PNG("image/png", "png"),

  /** A WebP picture. */
  WEBP("image/webp", "webp");

  private final String contentType;
  private final String extension;

  ImageFormat(String contentType, String extension) {
    this.contentType = contentType;
    this.extension = extension;
  }

  /**
   * The format with a content type.
   *
   * @param contentType a content type, such as {@code image/png}
   * @return the format, or empty when pictures may not have that type
   */
  public static Optional<ImageFormat> of(String contentType) {
    return Arrays.stream(values())
        .filter(format -> format.contentType.equals(contentType))
        .findFirst();
  }

  /**
   * The content type browsers send and are sent.
   *
   * @return the content type
   */
  public String contentType() {
    return contentType;
  }

  /**
   * The ending of a stored picture's name.
   *
   * @return the ending, without a dot
   */
  public String extension() {
    return extension;
  }
}
