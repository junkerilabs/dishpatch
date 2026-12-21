package dev.manish.dishpatch.review.domain;

/** Where the customer first posted a review. */
public enum ReviewSource {
  /** Google Maps. */
  GOOGLE,
  /** Yelp. */
  YELP,
  /** Anywhere else, such as a comment card. */
  OTHER
}
