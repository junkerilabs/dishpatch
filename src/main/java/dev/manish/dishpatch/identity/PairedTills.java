package dev.manish.dishpatch.identity;

import java.util.Set;
import java.util.UUID;

/** The tills that are paired to a location now (KAN-365). */
public interface PairedTills {

  /**
   * The location's tills. A program may be paired as one too.
   *
   * @param locationId the location
   * @return their device ids
   */
  Set<UUID> at(UUID locationId);

  /**
   * Who can enter a PIN on the location's tills.
   *
   * @param locationId the location
   * @return their user ids
   */
  Set<UUID> people(UUID locationId);
}
