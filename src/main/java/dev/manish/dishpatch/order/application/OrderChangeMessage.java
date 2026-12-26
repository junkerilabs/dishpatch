package dev.manish.dishpatch.order.application;

import java.util.Objects;
import java.util.UUID;

/**
 * An order change on its way between instances, with the restaurant it belongs to.
 *
 * @param tenantId the restaurant
 * @param change the change
 */
record OrderChangeMessage(UUID tenantId, OrderChange change) {

  /** Checks the parts are present. */
  OrderChangeMessage {
    Objects.requireNonNull(tenantId, "tenantId");
    Objects.requireNonNull(change, "change");
  }
}
