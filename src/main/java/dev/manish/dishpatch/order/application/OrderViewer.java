package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.util.Objects;
import java.util.UUID;

/**
 * Who reads orders (KAN-97): a customer sees their own, staff those at their locations (BR-007).
 */
public sealed interface OrderViewer {

  /**
   * Whether this caller may see the order.
   *
   * @param order the order
   * @return true for the customer's own order, or an order at the staff member's location
   */
  boolean maySee(Order order);

  /**
   * A signed-in customer.
   *
   * @param userId the customer
   */
  record Customer(UUID userId) implements OrderViewer {

    /** Checks the id is present. */
    public Customer {
      Objects.requireNonNull(userId, "userId");
    }

    @Override
    public boolean maySee(Order order) {
      return order.getCustomer() instanceof OrderCustomer.SignedIn signedIn
          && signedIn.userId().equals(userId);
    }
  }

  /**
   * A staff member, manager or owner.
   *
   * @param staff who is asking and the locations they work at
   */
  record Staff(StaffMember staff) implements OrderViewer {

    /** Checks the staff member is present. */
    public Staff {
      Objects.requireNonNull(staff, "staff");
    }

    @Override
    public boolean maySee(Order order) {
      return staff.worksAt(order.getLocationId());
    }
  }
}
