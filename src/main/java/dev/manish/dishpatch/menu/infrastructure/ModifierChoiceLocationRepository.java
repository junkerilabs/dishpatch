package dev.manish.dishpatch.menu.infrastructure;

import dev.manish.dishpatch.menu.domain.ModifierChoiceLocation;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves locations' own availability for shared modifier choices. */
public interface ModifierChoiceLocationRepository extends Repository<ModifierChoiceLocation, UUID> {

  /**
   * Saves a row and writes it now.
   *
   * @param row the row
   * @return the saved row
   */
  ModifierChoiceLocation saveAndFlush(ModifierChoiceLocation row);

  /**
   * Finds a location's availability for a choice.
   *
   * @param choiceId the choice
   * @param locationId the location
   * @return the row, or empty when the choice's own availability applies there
   */
  Optional<ModifierChoiceLocation> findByChoiceIdAndLocationId(UUID choiceId, UUID locationId);

  /**
   * The locations' availability for some choices.
   *
   * @param choiceIds the choices, all of one modifier group
   * @return the rows, by choice and location
   */
  @BoundedResult("the choices of one group (at most 50) times a restaurant's few locations")
  List<ModifierChoiceLocation> findByChoiceIdInOrderByChoiceIdAscLocationIdAsc(
      Collection<UUID> choiceIds);

  /**
   * Removes a location's availability for a choice.
   *
   * @param row the row
   */
  void delete(ModifierChoiceLocation row);

  /**
   * A location's own availability for shared choices.
   *
   * @param locationId the location
   * @return the rows
   */
  @BoundedResult("at most one row per shared choice, and a menu has a few hundred")
  List<ModifierChoiceLocation> findByLocationId(UUID locationId);
}
