package dev.manish.dishpatch.payment.domain;

/**
 * A saved card, as its owner recognizes it (KAN-113).
 *
 * @param id Stripe's id, such as {@code pm_123}
 * @param brand the network, such as {@code visa}
 * @param last4 the last four digits
 * @param expMonth the month it expires, 1 to 12
 * @param expYear the year it expires
 * @param isDefault whether Stripe's payment form offers it first
 */
public record SavedCard(
    String id, String brand, String last4, Long expMonth, Long expYear, boolean isDefault) {

  /** Leaves the card's details out of logs. */
  @Override
  public String toString() {
    return "SavedCard[id=%s]".formatted(id);
  }
}
