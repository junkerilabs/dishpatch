package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Errors of a restaurant's website design (KAN-311). */
public enum SiteDesignErrorCode implements ErrorCode {

  /** A preview link that ran out, was changed, or belongs to another restaurant. */
  SITE_PREVIEW_EXPIRED(HttpStatus.NOT_FOUND, "Preview link no longer works");

  private final HttpStatus status;
  private final String title;

  SiteDesignErrorCode(HttpStatus status, String title) {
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
