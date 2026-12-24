package dev.manish.dishpatch.payment.domain;

import dev.manish.dishpatch.shared.Money;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

/**
 * One movement inside a payout, such as an order's card payment or a refund (KAN-319).
 *
 * @param id the provider's id for the movement, such as {@code txn_123}
 * @param kind what moved the money
 * @param sourceId the provider's id for the charge, refund or dispute behind it, or empty
 * @param amount what it added to the payout before fees; negative when it took money
 * @param fee the processing and Dishpatch fees taken from it; negative when fees came back
 * @param at when it happened
 */
public record PayoutEntry(
    String id, Kind kind, Optional<String> sourceId, Money amount, Money fee, Instant at) {

  /** Checks the values are present. */
  public PayoutEntry {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(sourceId, "sourceId");
    Objects.requireNonNull(amount, "amount");
    Objects.requireNonNull(fee, "fee");
    Objects.requireNonNull(at, "at");
  }

  /** What moved the money. */
  public enum Kind {
    /** A card payment. */
    SALE,
    /** Money given back to a customer. */
    REFUND,
    /** A payment the customer's bank took back, or gave back after a won dispute. */
    DISPUTE,
    /** A fee charged on its own rather than on a payment. */
    FEE,
    /** Anything else, such as a correction by the provider. */
    OTHER
  }
}
