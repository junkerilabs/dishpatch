package dev.manish.dishpatch.identity;

import java.util.UUID;

/** Whether a location's tills record orders that guests paid to a delivery service. */
@FunctionalInterface
public interface TillDeliveryServices {

  /**
   * Whether the location uses any.
   *
   * @param locationId the location
   * @return true once a manager switched one on
   */
  boolean usedAt(UUID locationId);
}
