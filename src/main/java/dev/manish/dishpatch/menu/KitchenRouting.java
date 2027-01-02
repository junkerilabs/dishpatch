package dev.manish.dishpatch.menu;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Tells which stations a kitchen has, which one makes each dish of an order (KAN-369) and how each
 * dish stands out on its tickets.
 */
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
   * How much sooner the stations of a location start an order for later when they make one of its
   * dishes that takes longer (KAN-452).
   *
   * @param locationId the location
   * @return the time of each station that starts sooner, by station
   */
  Map<UUID, Duration> earlyStartsAt(UUID locationId);

  /**
   * Whether an order is ready once expo finished it. Otherwise staff mark it ready.
   *
   * @param locationId the location
   * @return true until a manager chooses otherwise
   */
  boolean expoMarksReadyAt(UUID locationId);

  /**
   * How some items stand out on the kitchen's tickets now: as each chose, or else as its category
   * did.
   *
   * @param itemIds the items, archived ones too
   * @return the mark of each item that has one, by item
   */
  Map<UUID, KitchenMark> marksOf(Collection<UUID> itemIds);

  /**
   * How spicy the menu's choices are now, for the chilis on the kitchen's tickets.
   *
   * @return the choices of the groups that have any
   */
  SpiceChoices spiceChoices();

  /**
   * A station.
   *
   * @param id its id
   * @param name its name, such as "Grill"
   */
  record Station(UUID id, String name) {}
}
