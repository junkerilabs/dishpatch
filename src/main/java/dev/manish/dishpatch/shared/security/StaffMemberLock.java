package dev.manish.dishpatch.shared.security;

import java.util.UUID;

/**
 * Locks a staff member's row until the caller's transaction ends, so work that reads a per-person
 * total and then adds to it — a manager's cumulative refund limit (KAN-254) — runs one request at a
 * time for that person instead of two concurrent requests both passing the limit.
 *
 * <p>It lives here, not in the identity module that implements it, because the payment module needs
 * it and may not depend on identity.
 */
public interface StaffMemberLock {

  /**
   * Locks the staff member's row in the current tenant until the transaction ends. Runs in the
   * caller's transaction; a read-only transaction cannot take the lock.
   *
   * @param userId the staff member
   * @throws IllegalStateException when the current tenant has no such user, so the caller fails
   *     closed instead of counting without the lock
   */
  void lock(UUID userId);
}
