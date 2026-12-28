package dev.manish.dishpatch.order;

import java.util.Objects;
import java.util.UUID;

/**
 * Who cancelled an order.
 *
 * @param id their id
 * @param operator whether they are a platform operator working inside the restaurant (KAN-350)
 *     rather than one of its users
 */
public record OrderCanceller(UUID id, boolean operator) {

  /** Checks the person is named. */
  public OrderCanceller {
    Objects.requireNonNull(id, "id");
  }
}
