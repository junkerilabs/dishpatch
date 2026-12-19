package dev.manish.dishpatch.shared.security;

import java.util.Set;
import java.util.UUID;

/**
 * The locations a staff member or manager works at (KAN-77), for modules that limit what staff see
 * and change to their own locations (BR-007). Read on each call, so an owner's change applies at
 * once. Owners act at every location and have none listed here.
 *
 * <p>It lives here, not in the identity module that implements it, because the menu and payment
 * modules need it and may not depend on identity.
 */
public interface ManagedLocations {

  /**
   * The locations a user works at.
   *
   * @param userId the user, in the current tenant
   * @return the location ids; empty for an owner, a customer or an unknown user
   */
  Set<UUID> of(UUID userId);
}
