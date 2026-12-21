package dev.manish.dishpatch.loyalty;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/**
 * Why points cannot be posted or paid with. The pay-with-points reasons are checked in the order
 * listed here.
 */
public enum LoyaltyErrorCode implements ErrorCode {

  /** No member with that id, or no user to make a member of, in the current tenant. */
  LOYALTY_MEMBER_NOT_FOUND(HttpStatus.NOT_FOUND, "Loyalty member not found"),

  /** The program does not offer paying with points. */
  LOYALTY_POINTS_DISABLED(HttpStatus.UNPROCESSABLE_CONTENT, "Paying with points is not available"),

  /** The points to redeem are zero or less. */
  LOYALTY_POINTS_NOT_POSITIVE(
      HttpStatus.UNPROCESSABLE_CONTENT, "Points to redeem must be a positive whole number"),

  /** The points to redeem are not a whole number of redemption blocks. */
  LOYALTY_POINTS_NOT_IN_BLOCKS(
      HttpStatus.UNPROCESSABLE_CONTENT, "Points must be redeemed in whole blocks"),

  /** The points to redeem are under the program's minimum. */
  LOYALTY_POINTS_BELOW_MINIMUM(
      HttpStatus.UNPROCESSABLE_CONTENT, "Not enough points for the minimum redemption"),

  /** The member's balance is smaller than the points to redeem or remove. */
  LOYALTY_INSUFFICIENT_POINTS(HttpStatus.UNPROCESSABLE_CONTENT, "Not enough points"),

  /** The points would pay more of the order than the program allows. */
  LOYALTY_POINTS_OVER_LIMIT(
      HttpStatus.UNPROCESSABLE_CONTENT, "Points can pay only part of this order");

  private final HttpStatus status;
  private final String title;

  /** Binds each code to the status it is sent with and the title people read. */
  LoyaltyErrorCode(HttpStatus status, String title) {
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
