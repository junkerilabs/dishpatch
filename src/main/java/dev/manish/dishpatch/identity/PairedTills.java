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

  /**
   * Remembers that a till asks staff why a dish comes off that the kitchen has (KAN-508). One that
   * did once always can.
   *
   * @param deviceId the till
   */
  void asksWhy(UUID deviceId);

  /**
   * Whether a till asked that before, so it is none of the older ones that can't.
   *
   * @param deviceId the till
   * @return true when it did
   */
  boolean hasAskedWhy(UUID deviceId);
}
