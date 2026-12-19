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
 * @param sendOrderEmails whether customers get order confirmation and status emails
 */
public record LocationSettings(
    PaymentMethods paymentMethods, Tips tips, SocialLinks socialLinks, boolean sendOrderEmails) {

  /** Fills in a default for every part left out. */
  public LocationSettings {
    paymentMethods = Objects.requireNonNullElse(paymentMethods, PaymentMethods.ONLINE_ONLY);
    tips = Objects.requireNonNullElse(tips, Tips.DEFAULT);
    socialLinks = Objects.requireNonNullElse(socialLinks, SocialLinks.NONE);
  }

  /**
   * The settings of a new location: online payment only, the usual tip suggestions, no links, and
   * order emails on.
   *
   * @return the starting settings
   */
  public static LocationSettings defaults() {
    return new LocationSettings(PaymentMethods.ONLINE_ONLY, Tips.DEFAULT, SocialLinks.NONE, true);
  }

  /**
   * How customers may pay.
   *
   * @param online card payment when ordering
   * @param cashOnDelivery cash to the driver
   * @param cashOnPickup cash at the counter
   */
  // skipcq: JAVA-W1035 a record of three flags with one shared value, not a class of constants
  public record PaymentMethods(boolean online, boolean cashOnDelivery, boolean cashOnPickup) {

    /** Online payment only. */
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
  // skipcq: JAVA-W1035 a record of four links with one shared value, not a class of constants
  public record SocialLinks(String website, String facebook, String instagram, String x) {

    /** No links. */
    public static final SocialLinks NONE = new SocialLinks(null, null, null, null);
  }
}
