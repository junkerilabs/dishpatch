package dev.manish.dishpatch.order.application;

import dev.manish.dishpatch.order.domain.Order;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.ManagedLocations;
import dev.manish.dishpatch.shared.security.StaffMember;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Who reads orders (KAN-97): a customer sees their own, staff those at their locations (BR-007).
 */
public sealed interface OrderViewer {

  /** The role of a customer; staff, managers and owners hold the others. */
  String CUSTOMER_ROLE = "CUSTOMER";

  /**
   * The signed-in caller.
   *
   * @param accessToken their access token
   * @param managedLocations which locations each staff member works at
   * @return a customer, or a staff member with the locations they work at now
   */
  static OrderViewer signedIn(Jwt accessToken, ManagedLocations managedLocations) {
    List<String> roles = accessToken.getClaimAsStringList(AccessTokenIssuer.ROLES_CLAIM);
    if (roles != null && roles.contains(CUSTOMER_ROLE)) {
      return new Customer(UUID.fromString(accessToken.getSubject()));
    }
    return new Staff(StaffMember.signedIn(accessToken, managedLocations));
  }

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
