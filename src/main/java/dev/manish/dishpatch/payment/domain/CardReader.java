package dev.manish.dishpatch.payment.domain;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * A card reader at the counter, as Stripe describes it (KAN-374).
 *
 * @param id Stripe's id for it
 * @param label what staff call it
 * @param deviceType the model, such as {@code stripe_s710}
 * @param serialNumber the number on its back
 * @param online whether Stripe heard from it lately
 * @param standsAt Stripe's id for where it stands
 * @param asking the payment it was asked for last, or empty when it did something else or nothing
 */
public record CardReader(
    String id,
    String label,
    String deviceType,
    String serialNumber,
    boolean online,
    String standsAt,
    Optional<Asking> asking) {

  /** Checks that everything is there. */
  public CardReader {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(label, "label");
    Objects.requireNonNull(deviceType, "deviceType");
    Objects.requireNonNull(serialNumber, "serialNumber");
    Objects.requireNonNull(standsAt, "standsAt");
    Objects.requireNonNull(asking, "asking");
  }

  /**
   * What became of one payment on the reader.
   *
   * @param paymentId the provider's id for the payment
   * @param progress how far it is
   * @param failureCode why it failed, such as {@code card_declined}, or empty
   * @param failureMessage the same in words, or empty
   */
  public record Asking(
      String paymentId, Progress progress, String failureCode, String failureMessage) {

    /**
     * Whether the guest pressed cancel on the reader.
     *
     * @return true when they did
     */
    public boolean endedByGuest() {
      return "customer_canceled".equals(failureCode);
    }

    /**
     * Whether the reader lost its connection meanwhile.
     *
     * @return true when it did, and only the payment itself tells whether the card was charged
     */
    public boolean lostConnection() {
      return "connection_error".equals(failureCode);
    }
  }

  /** How far a reader is with a payment. */
  public enum Progress {
    /** It waits for the card, or charges it. */
    IN_PROGRESS,
    /** The card was charged. */
    SUCCEEDED,
    /** It was not. */
    FAILED;

    /**
     * Reads Stripe's word for it.
     *
     * @param status such as {@code in_progress}
     * @return the same here
     */
    public static Progress fromStripe(String status) {
      return valueOf(status.toUpperCase(Locale.ROOT));
    }
  }
}
