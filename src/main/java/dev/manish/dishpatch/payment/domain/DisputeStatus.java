package dev.manish.dishpatch.payment.domain;

import java.util.Locale;
import java.util.Optional;

/**
 * Where a dispute stands, as Stripe reports it (KAN-223). The {@code WARNING_} statuses are
 * inquiries: the bank asked about the charge without taking the money yet.
 */
public enum DisputeStatus {
  /** An inquiry that waits for the restaurant's answer. */
  WARNING_NEEDS_RESPONSE,
  /** An inquiry the bank is reviewing. */
  WARNING_UNDER_REVIEW,
  /** An inquiry that closed without becoming a dispute. */
  WARNING_CLOSED,
  /** A dispute that waits for the restaurant's evidence. */
  NEEDS_RESPONSE,
  /** A dispute the bank is reviewing. */
  UNDER_REVIEW,
  /** The restaurant won; the money stays with it. */
  WON,
  /** The restaurant lost; the money went back to the customer. */
  LOST,
  /** The dispute was prevented before it became one. */
  PREVENTED;

  /**
   * Reads Stripe's status of a dispute.
   *
   * @param stripeStatus Stripe's status, such as {@code needs_response}
   * @return the status
   * @throws IllegalArgumentException for a status Stripe does not document
   */
  public static DisputeStatus fromStripe(String stripeStatus) {
    if (stripeStatus == null || stripeStatus.isBlank()) {
      throw new IllegalArgumentException("The dispute has no status");
    }
    return valueOf(stripeStatus.toUpperCase(Locale.ROOT));
  }

  /**
   * Whether the bank only asks about the charge, without having taken the money.
   *
   * @return true for the {@code WARNING_} statuses
   */
  public boolean inquiry() {
    return switch (this) {
      case WARNING_NEEDS_RESPONSE, WARNING_UNDER_REVIEW, WARNING_CLOSED -> true;
      case NEEDS_RESPONSE, UNDER_REVIEW, WON, LOST, PREVENTED -> false;
    };
  }

  /**
   * How the dispute ended, once it did.
   *
   * @return the outcome, or empty while it is open
   */
  public Optional<DisputeOutcome> outcome() {
    return switch (this) {
      case WON -> Optional.of(DisputeOutcome.WON);
      case LOST -> Optional.of(DisputeOutcome.LOST);
      case WARNING_CLOSED, PREVENTED -> Optional.of(DisputeOutcome.CLOSED);
      case WARNING_NEEDS_RESPONSE, WARNING_UNDER_REVIEW, NEEDS_RESPONSE, UNDER_REVIEW ->
          Optional.empty();
    };
  }
}
