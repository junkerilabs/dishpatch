package dev.manish.dishpatch.payment.domain;

import java.time.Instant;

/**
 * Access to one customer's saved cards for Stripe.js (KAN-113).
 *
 * @param customerId Stripe's id for the customer, which Stripe's kit for phones asks for too
 * @param clientSecret the secret, for that customer's browser only
 * @param expiresAt when it stops working
 */
public record SavedCardSession(String customerId, String clientSecret, Instant expiresAt) {

  /** Leaves the client secret out of logs. */
  @Override
  public String toString() {
    return "SavedCardSession[expiresAt=%s]".formatted(expiresAt);
  }
}
