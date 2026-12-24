package dev.manish.dishpatch.location.domain;

/**
 * How the storefront shows an announcement, and the rules one gets when staff choose none: an offer
 * greets a guest once per visit on the home page, an alert once per visit on whichever page they
 * open first, and a bar stays on every page.
 */
public enum AnnouncementType {

  /** A pop-up with something to buy, which may carry a promo code. */
  OFFER(AnnouncementPlacement.HOME_PAGE, AnnouncementFrequency.ONCE_PER_VISIT),

  /** A pop-up with something guests must know, such as an early closing. */
  ALERT(AnnouncementPlacement.EVERY_PAGE, AnnouncementFrequency.ONCE_PER_VISIT),

  /** A bar across the top of the page. */
  BAR(AnnouncementPlacement.EVERY_PAGE, AnnouncementFrequency.ALWAYS);

  private final AnnouncementPlacement defaultPlacement;
  private final AnnouncementFrequency defaultFrequency;

  AnnouncementType(AnnouncementPlacement defaultPlacement, AnnouncementFrequency defaultFrequency) {
    this.defaultPlacement = defaultPlacement;
    this.defaultFrequency = defaultFrequency;
  }

  /**
   * Where one shows when staff choose no page.
   *
   * @return the pages
   */
  public AnnouncementPlacement defaultPlacement() {
    return defaultPlacement;
  }

  /**
   * How often a guest sees one when staff choose nothing.
   *
   * @return the frequency
   */
  public AnnouncementFrequency defaultFrequency() {
    return defaultFrequency;
  }
}
