package dev.manish.dishpatch.identity;

import java.util.UUID;

/**
 * Operators' sessions inside a restaurant (KAN-349), as the platform ends them when the restaurant
 * stops being served. Identity owns the sessions and implements this.
 */
public interface OperatorAccessSessions {

  /**
   * Ends every operator's session inside a restaurant, in the caller's transaction.
   *
   * @param tenantId the restaurant
   */
  void endAllIn(UUID tenantId);
}
