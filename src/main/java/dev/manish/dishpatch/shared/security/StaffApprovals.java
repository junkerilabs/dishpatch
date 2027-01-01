package dev.manish.dishpatch.shared.security;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

/**
 * Uses a manager's approval for something a staff member may not do alone (KAN-363). The manager
 * gives it by entering their PIN on the staff member's till.
 *
 * <p>It lives here, not in the identity module that implements it, because the modules that ask for
 * approvals may not depend on identity.
 */
public interface StaffApprovals {

  /**
   * Uses an approval up, in the caller's transaction, so it is spent exactly when the action
   * happens.
   *
   * @param approvalId the approval
   * @param action what it must allow
   * @param orderId the order it must be about, or empty when it is about none
   * @param amount the money it must be for, exactly, or empty when the action has none
   * @param requestedBy the staff member it must have been given to
   * @param locationId where the action happens; the till it was given on must be there, and so was
   *     a manager of that location
   * @return the manager or owner who gave it
   * @throws dev.manish.dishpatch.shared.error.DomainException when there is no such approval, it
   *     was used, or it is too old
   */
  UUID use(
      UUID approvalId,
      ApprovedAction action,
      Optional<UUID> orderId,
      Optional<BigDecimal> amount,
      UUID requestedBy,
      UUID locationId);
}
