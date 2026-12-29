package dev.manish.dishpatch.menu;

import java.util.Map;
import java.util.UUID;

/** Tells an order which station of the kitchen makes each of its dishes (KAN-369). */
public interface KitchenRouting {

  /**
   * The stations that make some items at a location now.
   *
   * @param locationId the location
   * @param categories the category of each item, by item
   * @return the station of each item that has one, by item; the others are for expo alone
   */
  Map<UUID, Station> stationsOf(UUID locationId, Map<UUID, UUID> categories);

  /**
   * A station.
   *
   * @param id its id
   * @param name its name, such as "Grill"
   */
  record Station(UUID id, String name) {}
}
