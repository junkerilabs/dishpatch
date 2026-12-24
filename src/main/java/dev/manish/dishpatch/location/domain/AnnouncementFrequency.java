package dev.manish.dishpatch.location.domain;

/** How often one guest sees an announcement; the storefront remembers it in the guest's browser. */
public enum AnnouncementFrequency {

  /** Every time a page it shows on opens, until the guest closes it. */
  ALWAYS,

  /** Once in each visit. */
  ONCE_PER_VISIT,

  /** Once a day. */
  ONCE_PER_DAY,

  /** Once, ever. */
  ONCE
}
