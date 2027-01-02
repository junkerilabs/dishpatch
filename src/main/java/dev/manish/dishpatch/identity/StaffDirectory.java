package dev.manish.dishpatch.identity;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The people who work for the bound tenant, by the names they go by, for modules that keep records
 * of their work (KAN-495). Identity owns the accounts and implements this.
 */
public interface StaffDirectory {

  /**
   * Everyone who works at a location now: its active staff and managers, and the active owners.
   *
   * @param locationId the location
   * @return the people, by name
   */
  List<StaffPerson> at(UUID locationId);

  /**
   * One person who works there now.
   *
   * @param locationId the location
   * @param userId the person
   * @return the person, or empty when they don't work at the location
   */
  Optional<StaffPerson> find(UUID locationId, UUID userId);

  /**
   * The numbers that payroll knows people by, of those who have one (KAN-512).
   *
   * @param userIds the people, those who left too
   * @return the number of each
   */
  Map<UUID, String> numbers(Collection<UUID> userIds);

  /**
   * Someone who works for the restaurant.
   *
   * @param id the user
   * @param name the name people read
   */
  record StaffPerson(UUID id, String name) {

    /** Checks the parts are present. */
    public StaffPerson {
      Objects.requireNonNull(id, "id");
      Objects.requireNonNull(name, "name");
    }
  }
}
