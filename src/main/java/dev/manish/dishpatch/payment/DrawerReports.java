package dev.manish.dishpatch.payment;

import dev.manish.dishpatch.shared.security.StaffMember;
import java.util.UUID;

/** Reads what drawer sessions came to (KAN-377), such as for printing. */
public interface DrawerReports {

  /**
   * What a session came to, for a manager or an owner, or whoever closed it.
   *
   * @param locationId the location
   * @param sessionId the session
   * @param staff who is asking
   * @return the report
   * @throws dev.manish.dishpatch.shared.error.DomainException with {@code NOT_FOUND} when the
   *     location has no such session, or {@link PaymentErrorCode#DRAWER_NEEDS_MANAGER}
   */
  DrawerReport read(UUID locationId, UUID sessionId, StaffMember staff);

  /**
   * The same report for a task that {@link #read} already allowed.
   *
   * @param sessionId a session of the current tenant
   * @return the report
   */
  DrawerReport of(UUID sessionId);
}
