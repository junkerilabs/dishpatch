package dev.manish.dishpatch.location.domain;

import java.util.List;
import java.util.Objects;

/**
 * The options the storefront and checkout read from a location as a whole, stored as one JSON
 * document. Every part has a default, so a document saved before a part existed still reads.
 *
 * @param paymentMethods how customers may pay
 * @param tips whether tips are offered and which percentages are suggested
 * @param socialLinks the location's pages elsewhere
 * @param sendOrderEmails whether customers get emails about their orders, cancellations included
 * @param scheduledOrders whether guests may order for a later time, and how far ahead
 */
public record LocationSettings(
    PaymentMethods paymentMethods,
    Tips tips,
    SocialLinks socialLinks,
    boolean sendOrderEmails,
    ScheduledOrders scheduledOrders) {

  /** Fills in a default for every part left out. */
  public LocationSettings {
    paymentMethods = Objects.requireNonNullElse(paymentMethods, PaymentMethods.ONLINE_ONLY);
    tips = Objects.requireNonNullElse(tips, Tips.DEFAULT);
    socialLinks = Objects.requireNonNullElse(socialLinks, SocialLinks.NONE);
    scheduledOrders = Objects.requireNonNullElse(scheduledOrders, ScheduledOrders.OFF);
  }

  /**
   * The settings of a new location: online payment only, the usual tip suggestions, no links, order
   * emails on, and orders for as soon as possible only.
   *
   * @return the starting settings
   */
  public static LocationSettings defaults() {
    return new LocationSettings(
        PaymentMethods.ONLINE_ONLY, Tips.DEFAULT, SocialLinks.NONE, true, ScheduledOrders.OFF);
  }

  /**
   * How customers may pay.
   *
   * @param online card payment when ordering
   * @param cashOnDelivery cash to the driver
   * @param cashOnPickup cash at the counter
   */
  public record PaymentMethods(boolean online, boolean cashOnDelivery, boolean cashOnPickup) {

    /** Online payment only. */
    // skipcq: JAVA-W1035 a shared value of a record, not a class of constants
    public static final PaymentMethods ONLINE_ONLY = new PaymentMethods(true, false, false);
  }

  /**
   * Tips offered at checkout.
   *
   * @param enabled whether customers can add a tip
   * @param percentages the suggested percentages, in the order shown
   */
  public record Tips(boolean enabled, List<Integer> percentages) {

    /** Tips on, with the suggestions the legacy storefront showed. */
    public static final Tips DEFAULT = new Tips(true, List.of(10, 15, 18, 20));

    /** Copies the percentages so the record stays unchangeable. */
    public Tips {
      percentages = List.copyOf(Objects.requireNonNullElse(percentages, List.of()));
    }
  }

  /**
   * The location's pages elsewhere. Each is an absolute URL, or null when there is none.
   *
   * @param website the location's own site
   * @param facebook its Facebook page
   * @param instagram its Instagram profile
   * @param x its X (formerly Twitter) profile
   */
  public record SocialLinks(String website, String facebook, String instagram, String x) {

    /** No links. */
    // skipcq: JAVA-W1035 a shared value of a record, not a class of constants
    public static final SocialLinks NONE = new SocialLinks(null, null, null, null);
  }

  /**
   * Orders for a later time (KAN-298).
   *
   * @param enabled whether guests may ask for a later time
   * @param daysAhead how many days after today the last date they may ask for is
   */
  public record ScheduledOrders(boolean enabled, int daysAhead) {

    /** The furthest a location may let guests order, which the hours lookahead covers. */
    public static final int MAX_DAYS_AHEAD = BusinessHours.LOOKAHEAD_DAYS - 1;

    /** Off, and two weeks ahead once turned on. */
    // skipcq: JAVA-W1035 a shared value of a record, not a class of constants
    public static final ScheduledOrders OFF = new ScheduledOrders(false, 14);
  }
}
