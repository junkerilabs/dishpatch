package dev.manish.dishpatch.location.application;

import java.util.UUID;
import org.springframework.security.core.Authentication;

/**
 * The one place that decides whether a signed-in member of staff may manage a location, used from
 * method security as {@code @PreAuthorize("@locationAccess.canManage(#locationId,
 * authentication)")} by every location-scoped endpoint, so the rule never has to be repeated in a
 * controller.
 *
 * <p>Owners manage every location of their restaurant. Until location managers come back (KAN-77,
 * deferred in the Dec 18 re-plan), so do managers; when assignments exist, this method checks them
 * for managers and nothing else changes. A location of another restaurant is never found, because
 * every read is filtered by the bound tenant, so it answers 404 rather than 403.
 */
public final class LocationAccess {

  /** The bean name method security refers to. */
  public static final String NAME = "locationAccess";

  /**
   * Whether the caller may change a location.
   *
   * @param locationId the location
   * @param authentication the signed-in caller
   * @return true for owners and managers of the restaurant
   */
  public boolean canManage(UUID locationId, Authentication authentication) {
    return locationId != null
        && authentication != null
        && authentication.getAuthorities().stream()
            .anyMatch(authority ->
                "ROLE_OWNER".equals(authority.getAuthority())
                    || "ROLE_MANAGER".equals(authority.getAuthority()));
  }
}
