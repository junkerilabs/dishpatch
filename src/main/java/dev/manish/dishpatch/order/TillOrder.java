package dev.manish.dishpatch.order;

import dev.manish.dishpatch.shared.Money;
import java.util.Objects;
import java.util.UUID;

/**
 * What a till needs to know of an order to take its payments, or to put them right.
 *
 * @param id the order
 * @param locationId its location
 * @param payable whether a till may take a payment for it: one that is not paid online, not paid
 *     yet, not cancelled, and not free
 * @param paid whether nothing is left to pay
 * @param adjustable whether its payments may still be changed: it was not cancelled and nothing of
 *     it was refunded
 * @param total what it comes to
 * @param held what tills took for it and did not give back, refunds aside
 * @param due what is still to be paid
 * @param giveBack what the guest paid more than it comes to since staff changed it
 */
public record TillOrder(
    UUID id,
    UUID locationId,
    boolean payable,
    boolean paid,
    boolean adjustable,
    Money total,
    Money held,
    Money due,
    Money giveBack) {

  /** Checks the parts are present. */
  public TillOrder {
    Objects.requireNonNull(id, "id");
    Objects.requireNonNull(locationId, "locationId");
    Objects.requireNonNull(total, "total");
    Objects.requireNonNull(held, "held");
    Objects.requireNonNull(due, "due");
    Objects.requireNonNull(giveBack, "giveBack");
  }
}
