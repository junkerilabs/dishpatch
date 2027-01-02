package dev.manish.dishpatch.loyalty;

import dev.manish.dishpatch.shared.error.ErrorCode;
import org.springframework.http.HttpStatus;

/**
 * Why points cannot be posted or paid with, and why a change to the program is refused. The
 * pay-with-points reasons are checked in the order listed here.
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
      HttpStatus.UNPROCESSABLE_CONTENT, "Points can pay only part of this order"),

  /** An order chose points or a reward where the program is off or does not run. */
  LOYALTY_PROGRAM_OFF(HttpStatus.UNPROCESSABLE_CONTENT, "The rewards program is not active here"),

  /** A guest's order chose points or a reward. */
  LOYALTY_SIGN_IN_REQUIRED(HttpStatus.UNPROCESSABLE_CONTENT, "Sign in to use your points"),

  /** An order chose points or a reward for a member who left the program. */
  LOYALTY_MEMBERSHIP_LEFT(
      HttpStatus.UNPROCESSABLE_CONTENT, "Join the rewards program to use your points"),

  /** An order chose both a reward and points; only one may be used. */
  LOYALTY_REWARD_AND_POINTS(
      HttpStatus.UNPROCESSABLE_CONTENT, "Choose either a reward or points, not both"),

  /**
   * The reward an order chose cannot be used on it: it does not exist, is not offered now or here,
   * is sold out, needs a higher tier, was used as often as allowed, needs a bigger subtotal or
   * takes nothing off. The detail says which.
   */
  LOYALTY_REWARD_UNAVAILABLE(
      HttpStatus.UNPROCESSABLE_CONTENT, "That reward can't be used on this order"),

  /** The order was handed over and taken back: its points were earned on what it came to then. */
  LOYALTY_ORDER_EARNED(HttpStatus.UNPROCESSABLE_CONTENT, "This order earned its points already"),

  /** Another tier that is not archived has the same name, in any case. */
  LOYALTY_TIER_NAME_TAKEN(HttpStatus.CONFLICT, "A tier with that name already exists"),

  /** Another tier that is not archived starts at the same points. */
  LOYALTY_TIER_THRESHOLD_TAKEN(
      HttpStatus.CONFLICT, "Another tier already starts at that many points"),

  /** The program already has as many tiers as it may. */
  LOYALTY_TIER_LIMIT(HttpStatus.UNPROCESSABLE_CONTENT, "The program has the most tiers it may"),

  /** A program with the most rewards that are not archived cannot get another (KAN-280). */
  LOYALTY_REWARD_LIMIT(HttpStatus.UNPROCESSABLE_CONTENT, "The program has the most rewards it may"),

  /** A program with the most campaigns that are not archived cannot get another (KAN-280). */
  LOYALTY_CAMPAIGN_LIMIT(
      HttpStatus.UNPROCESSABLE_CONTENT, "The program has the most campaigns it may"),

  /** The tier a change names does not exist, or is archived. */
  LOYALTY_TIER_UNKNOWN(HttpStatus.UNPROCESSABLE_CONTENT, "That tier doesn't exist"),

  /** A menu item a change names does not exist in the tenant. */
  LOYALTY_MENU_ITEM_UNKNOWN(HttpStatus.UNPROCESSABLE_CONTENT, "That menu item doesn't exist"),

  /** A location a change names does not exist, or is archived. */
  LOYALTY_LOCATION_UNKNOWN(HttpStatus.UNPROCESSABLE_CONTENT, "That location doesn't exist"),

  /** A reward or campaign still names the tier as its minimum, so it cannot go away yet. */
  LOYALTY_TIER_IN_USE(HttpStatus.CONFLICT, "A reward or campaign still needs this tier"),

  /** The tier, reward or campaign is archived, so it must be restored before it is changed. */
  LOYALTY_ARCHIVED(HttpStatus.CONFLICT, "Restore it before changing it"),

  /** A manual adjustment adds or removes more points than the caller's role allows at once. */
  LOYALTY_ADJUSTMENT_OVER_LIMIT(
      HttpStatus.UNPROCESSABLE_CONTENT, "That adjustment is over your limit"),

  /** A member of staff tries to adjust their own points, or approve an adjustment of them. */
  LOYALTY_ADJUSTMENT_SELF(HttpStatus.UNPROCESSABLE_CONTENT, "You can't adjust your own points"),

  /** No adjustment waiting for an owner has that id here. */
  LOYALTY_PENDING_ADJUSTMENT_NOT_FOUND(HttpStatus.NOT_FOUND, "Adjustment request not found"),

  /** The adjustment request was already approved or declined. */
  LOYALTY_PENDING_ADJUSTMENT_DECIDED(
      HttpStatus.CONFLICT, "That adjustment request was already decided"),

  /** A tier override would end in the past. */
  LOYALTY_OVERRIDE_END_PAST(HttpStatus.UNPROCESSABLE_CONTENT, "The end date must be in the future"),

  /** A list's filters contradict each other. */
  LOYALTY_INVALID_FILTER(HttpStatus.BAD_REQUEST, "The filters are not valid"),

  /** A report's dates or time zone are not valid. */
  LOYALTY_INVALID_PERIOD(HttpStatus.BAD_REQUEST, "The period is not valid"),

  /** A history cursor that this API did not hand out, or that was changed. */
  LOYALTY_CURSOR_INVALID(HttpStatus.BAD_REQUEST, "Invalid page cursor");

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
