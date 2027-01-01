package dev.manish.dishpatch.menu;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Tells an order the tables and courses that staff name on it (KAN-485, KAN-486). */
public interface DiningRooms {

  /**
   * One table of a location. A till that was offline may still name one that was removed since.
   *
   * @param locationId the location
   * @param tableId the table
   * @return the table, or empty when the location never had it
   */
  Optional<Seat> table(UUID locationId, UUID tableId);

  /**
   * Some courses of a location, with the same allowance for removed ones.
   *
   * @param locationId the location
   * @param courseIds the courses
   * @return those that the location has or had, by id
   */
  Map<UUID, Course> courses(UUID locationId, Collection<UUID> courseIds);

  /**
   * Where guests sit.
   *
   * @param tableId the table
   * @param name its name or number
   */
  record Seat(UUID tableId, String name) {}

  /**
   * A course.
   *
   * @param id its id
   * @param name its name, such as "Starters"
   * @param number when it is served, from 1
   */
  record Course(UUID id, String name, int number) {}
}
