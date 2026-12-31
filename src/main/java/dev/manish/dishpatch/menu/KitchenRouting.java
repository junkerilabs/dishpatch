package dev.manish.dishpatch.menu;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Tells which stations a kitchen has and which one makes each dish of an order (KAN-369). */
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
   * The stations of a location's kitchen now.
   *
   * @param locationId the location
   * @return the stations, in the kitchen's order; empty for a kitchen that has none
   */
  List<Station> stationsAt(UUID locationId);

  /**
   * A station.
   *
   * @param id its id
   * @param name its name, such as "Grill"
   */
  record Station(UUID id, String name) {}
}
