package dev.manish.dishpatch.location.domain;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/** The location module's problem codes (CONTRIBUTING, Errors). */
public enum LocationErrorCode implements ErrorCode {

  /** Another location of the restaurant, archived or not, already uses the slug. */
  LOCATION_SLUG_TAKEN(HttpStatus.CONFLICT, "Location URL name already used"),

  /** The time zone is not a known IANA zone id. */
  INVALID_TIME_ZONE(HttpStatus.BAD_REQUEST, "Unknown time zone"),

  /** An early closure must end after now and within a week. */
  INVALID_CLOSURE(HttpStatus.UNPROCESSABLE_CONTENT, "Closure must end within the next week"),

  /** The currency is not a known ISO 4217 code with a fixed number of decimal places. */
  INVALID_CURRENCY(HttpStatus.BAD_REQUEST, "Unknown currency"),

  /** Another zone of the location already has the name. */
  DELIVERY_ZONE_NAME_TAKEN(HttpStatus.CONFLICT, "Delivery zone name already used"),

  /** The location already has as many announcements as it may. */
  ANNOUNCEMENT_LIMIT_REACHED(HttpStatus.CONFLICT, "Too many announcements"),

  /** An announcement has no text, or ends before it starts. */
  INVALID_ANNOUNCEMENT(HttpStatus.BAD_REQUEST, "Invalid announcement"),

  /** The location already has as many zones as it may. */
  DELIVERY_ZONE_LIMIT_REACHED(HttpStatus.CONFLICT, "Too many delivery zones"),

  /** A zone's shape is incomplete or its edges cross. */
  INVALID_DELIVERY_ZONE(HttpStatus.BAD_REQUEST, "Invalid delivery zone"),

  /** Google found no place for the address. */
  ADDRESS_NOT_FOUND(HttpStatus.UNPROCESSABLE_CONTENT, "Address not found on the map"),

  /** No Google Maps server key is configured, so addresses cannot be looked up. */
  MAPS_NOT_CONFIGURED(HttpStatus.SERVICE_UNAVAILABLE, "Maps not set up"),

  /** Today's geocoding budget, for this restaurant or the whole platform, is spent. */
  MAPS_BUDGET_EXHAUSTED(HttpStatus.TOO_MANY_REQUESTS, "Address lookups are used up for today"),

  /** Google Maps could not be reached or refused the request. */
  MAPS_UNAVAILABLE(HttpStatus.BAD_GATEWAY, "Maps service unavailable"),

  /** The plan does not exist, or is no longer offered to locations not already on it. */
  PLAN_NOT_AVAILABLE(HttpStatus.UNPROCESSABLE_CONTENT, "Plan not available"),

  /** A billing change is not allowed, such as a note that is too long. */
  INVALID_BILLING(HttpStatus.BAD_REQUEST, "Invalid billing change"),

  /** Fee-payer option 3 stays off until an operator turns its platform flag on (KAN-228). */
  FEE_PAYER_NOT_AVAILABLE(HttpStatus.UNPROCESSABLE_CONTENT, "This fee payer is not available"),

  /** Another category already has the name, whatever its case. */
  LOCATION_CATEGORY_NAME_TAKEN(HttpStatus.CONFLICT, "Category name already used"),

  /** The platform has the most categories it may. */
  LOCATION_CATEGORY_LIMIT_REACHED(HttpStatus.CONFLICT, "Category limit reached"),

  /** A new order does not list every category in use exactly once. */
  LOCATION_CATEGORY_ORDER_INVALID(HttpStatus.BAD_REQUEST, "Category order does not match"),

  /** A category to assign is unknown or archived, or a location would have too many. */
  LOCATION_CATEGORIES_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "Categories not accepted"),

  /** A setting or secret the provider does not have, or a value in the wrong form (KAN-145). */
  INTEGRATION_SETTING_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "Integration setting not valid"),

  /** An integration was turned on before every setting and secret it needs was saved. */
  INTEGRATION_INCOMPLETE(HttpStatus.UNPROCESSABLE_CONTENT, "Integration settings are missing"),

  /** A test or disconnect of an integration the location has not connected. */
  INTEGRATION_NOT_CONNECTED(HttpStatus.NOT_FOUND, "Integration not connected");

  private final HttpStatus status;
  private final String title;

  LocationErrorCode(HttpStatus status, String title) {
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
