package dev.manish.dishpatch.order.application;

import java.util.Objects;
import java.util.UUID;

/**
 * A change on its way between instances, with the restaurant it belongs to. An instance of the
 * version before calls skips a message without an order.
 *
 * @param tenantId the restaurant
 * @param change the change to an order, or null when it is about a call
 * @param call the change to a call, or null when it is about an order
 */
record OrderChangeMessage(UUID tenantId, OrderChange change, CallChange call) {

  /** Checks that it is about one thing. */
  OrderChangeMessage {
    Objects.requireNonNull(tenantId, "tenantId");
    if ((change == null) == (call == null)) {
      throw new IllegalArgumentException("A message is about an order or a call");
    }
  }

  static OrderChangeMessage about(UUID tenantId, LiveChange what) {
    return switch (what) {
      case OrderChange change -> new OrderChangeMessage(tenantId, change, null);
      case CallChange call -> new OrderChangeMessage(tenantId, null, call);
    };
  }

  /** The change itself. */
  LiveChange what() {
    return change == null ? call : change;
  }
}
