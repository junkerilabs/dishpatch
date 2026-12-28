package dev.manish.dishpatch.platform.domain;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Errors of a restaurant's website design (KAN-311). */
public enum SiteDesignErrorCode implements ErrorCode {

  /** A preview link that ran out, was changed, or belongs to another restaurant. */
  SITE_PREVIEW_EXPIRED(HttpStatus.NOT_FOUND, "Preview link no longer works"),

  /** An order that misses a published section, names one twice or gives the wrong type. */
  SITE_SECTIONS_MISMATCH(
      HttpStatus.UNPROCESSABLE_CONTENT, "The sections don't match the published home page"),

  /** The owner's draft already holds the most sections a home page has. */
  SITE_SECTIONS_FULL(HttpStatus.UNPROCESSABLE_CONTENT, "The home page is full");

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
