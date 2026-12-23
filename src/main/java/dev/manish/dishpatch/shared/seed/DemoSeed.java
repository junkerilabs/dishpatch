package dev.manish.dishpatch.shared.seed;

import java.util.UUID;

/**
 * What the demo seed has built so far, handed from one step to the next.
 *
 * @param tenantId the demo tenant, once its step ran
 * @param locationId the demo location, once its step ran
 * @param ownerId the demo owner, once the users' step ran
 */
public record DemoSeed(UUID tenantId, UUID locationId, UUID ownerId) {

  /** Nothing built yet. */
  public static final DemoSeed NOTHING = new DemoSeed(null, null, null);

  /**
   * The same, with the tenant.
   *
   * @param id the demo tenant
   * @return the new state
   */
  public DemoSeed withTenantId(UUID id) {
    return new DemoSeed(id, locationId, ownerId);
  }

  /**
   * The same, with the location.
   *
   * @param id the demo location
   * @return the new state
   */
  public DemoSeed withLocationId(UUID id) {
    return new DemoSeed(tenantId, id, ownerId);
  }

  /**
   * The same, with the owner.
   *
   * @param id the demo owner
   * @return the new state
   */
  public DemoSeed withOwnerId(UUID id) {
    return new DemoSeed(tenantId, locationId, id);
  }
}
