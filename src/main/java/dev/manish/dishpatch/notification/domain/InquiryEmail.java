package dev.manish.dishpatch.notification.domain;

/**
 * An email about an inquiry. The names are part of stored task names, so a renamed one loses the
 * emails still waiting to be sent.
 */
public enum InquiryEmail {
  /** Tells the guest their inquiry arrived. */
  GUEST,
  /** Hands the inquiry to the location. */
  LOCATION
}
