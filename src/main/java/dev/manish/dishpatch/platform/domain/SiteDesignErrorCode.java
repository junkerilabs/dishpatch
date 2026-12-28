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

  /** The home page, or the owner's draft of it, already holds the most sections it can. */
  SITE_SECTIONS_FULL(HttpStatus.UNPROCESSABLE_CONTENT, "The home page is full"),

  /** Content from the owner that adds, drops or repeats an HTML block, which only operators do. */
  SITE_HTML_BLOCKS_MISMATCH(
      HttpStatus.UNPROCESSABLE_CONTENT, "HTML blocks can only be moved or hidden"),

  /** HTML with nothing in it that may be shown, such as only a script. */
  SITE_HTML_BLOCK_EMPTY(HttpStatus.UNPROCESSABLE_CONTENT, "Nothing in the HTML can be shown"),

  /** No such HTML block on this restaurant's home page. */
  SITE_HTML_BLOCK_NOT_FOUND(HttpStatus.NOT_FOUND, "HTML block not found"),

  /** No such custom script, or saved version of one, on this restaurant's website. */
  SITE_SCRIPT_NOT_FOUND(HttpStatus.NOT_FOUND, "Script not found"),

  /** The website already has the most custom scripts it can. */
  SITE_SCRIPTS_FULL(HttpStatus.UNPROCESSABLE_CONTENT, "The website has too many scripts");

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
