package dev.manish.dishpatch.shared.media;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Errors of image uploads (KAN-82). */
public enum MediaErrorCode implements ErrorCode {

  /** No upload with that id is in the folder the upload was signed for. */
  IMAGE_NOT_FOUND(HttpStatus.UNPROCESSABLE_CONTENT, "Uploaded image not found"),

  /** The upload is not an allowed image format, or too large in bytes or pixels; it is deleted. */
  INVALID_IMAGE(HttpStatus.UNPROCESSABLE_CONTENT, "Image not accepted"),

  /** No Cloudinary account is configured. */
  MEDIA_NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "Image uploads are not set up"),

  /** Cloudinary could not be reached or answered with an error. */
  MEDIA_UNAVAILABLE(HttpStatus.BAD_GATEWAY, "Image service unavailable");

  private final HttpStatus status;
  private final String title;

  MediaErrorCode(HttpStatus status, String title) {
    this.status = status;
    this.title = title;
  }

  @Override
  public HttpStatus status() {
    return status;
  }

  @Override
  public String title() {
    return title;
  }
}
