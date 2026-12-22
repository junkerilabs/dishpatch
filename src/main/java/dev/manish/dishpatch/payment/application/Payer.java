package dev.manish.dishpatch.payment.application;

import dev.manish.dishpatch.order.PayableOrder;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.util.Objects;
import java.util.UUID;

/**
 * Who asks to pay for an order (BR-006). The order's customer always pays; staff only start the
 * payment for an order at a location they manage, and are never the payer.
 */
public sealed interface Payer {

  /**
   * Whether this caller may start a payment for the order.
   *
   * @param order the order
   * @return true when it is the customer's own order, or staff manage its location
   */
  boolean mayPayFor(PayableOrder order);

  /**
   * The signed-in customer, for their own orders.
   *
   * @param userId the customer
   */
  record Customer(UUID userId) implements Payer {

    /** Checks the id is present. */
    public Customer {
      Objects.requireNonNull(userId, "userId");
    }

    @Override
    public boolean mayPayFor(PayableOrder order) {
      return order.placedBy(userId);
    }
  }

  /**
   * A manager or owner taking a payment for a customer's order.
   *
   * @param staff who is asking and which locations they manage
   */
  record Staff(StaffMember staff) implements Payer {

    /** Checks the staff member is present. */
    public Staff {
      Objects.requireNonNull(staff, "staff");
    }

    @Override
    public boolean mayPayFor(PayableOrder order) {
      return staff.worksAt(order.locationId());
    }
  }
}
