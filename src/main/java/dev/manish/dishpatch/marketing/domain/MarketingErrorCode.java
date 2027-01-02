package dev.manish.dishpatch.marketing.domain;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** Why an automatic email can't be saved as the owner wrote it. */
public enum MarketingErrorCode implements ErrorCode {

  /** The parts of the offer don't belong together, or a number is out of its range. */
  AUTOMATIC_EMAIL_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "Automatic email is not valid"),

  /** An email that is about an offer is switched on without one. */
  AUTOMATIC_EMAIL_NEEDS_OFFER(
      HttpStatus.UNPROCESSABLE_CONTENT, "Choose an offer before switching this email on"),

  /** The free dish isn't on the menu of any open location. */
  AUTOMATIC_EMAIL_DISH_NOT_FOUND(
      HttpStatus.UNPROCESSABLE_CONTENT, "The free dish is not on the menu"),

  /** The restaurant has no open location, whose postal address every offer has to show. */
  AUTOMATIC_EMAIL_NEEDS_LOCATION(
      HttpStatus.UNPROCESSABLE_CONTENT, "Offers need an open location with its address");

  private final HttpStatus status;
  private final String title;

  /** Binds each code to the status it is sent with and the title people read. */
  MarketingErrorCode(HttpStatus status, String title) {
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
