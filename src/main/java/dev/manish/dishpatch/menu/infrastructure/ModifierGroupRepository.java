package dev.manish.dishpatch.menu.infrastructure;

import dev.manish.dishpatch.menu.SpiceChoices;
import dev.manish.dishpatch.menu.domain.ModifierGroup;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Reads and saves the current tenant's menu rows of this kind, archived ones included. */
public interface ModifierGroupRepository extends Repository<ModifierGroup, UUID> {

  /**
   * Saves a new or changed row.
   *
   * @param row the row
   * @return the saved row
   */
  ModifierGroup save(ModifierGroup row);

  /**
   * Saves a row and writes the change now, so the returned row carries its new version.
   *
   * @param row the row
   * @return the saved row
   */
  ModifierGroup saveAndFlush(ModifierGroup row);

  /**
   * Finds a row of the current tenant, with its choices: every answer about a group lists them.
   *
   * @param id the id
   * @return the row, or empty when the tenant has no such row
   */
  @EntityGraph(attributePaths = "choices")
  Optional<ModifierGroup> findById(UUID id);

  /**
   * A location's own modifier groups, archived ones included, by name, with their choices.
   *
   * @param locationId the location
   * @return the groups
   */
  @EntityGraph(attributePaths = "choices")
  @BoundedResult("a location has tens of modifier groups")
  List<ModifierGroup> findByLocationIdOrderByNameAscIdAsc(UUID locationId);

  /**
   * The modifier groups every location shares, archived ones included, by name, with their choices.
   *
   * @return the groups
   */
  @EntityGraph(attributePaths = "choices")
  @BoundedResult("a brand has tens of shared modifier groups")
  List<ModifierGroup> findByLocationIdIsNullOrderByNameAscIdAsc();

  /**
   * Finds several groups at once.
   *
   * @param ids the group ids
   * @return the groups this tenant has
   */
  @BoundedResult("the groups one item offers, a handful")
  List<ModifierGroup> findByIdIn(Collection<UUID> ids);

  /**
   * Finds the group a choice belongs to.
   *
   * @param choiceId the choice
   * @return the group, or empty when the restaurant has no such choice
   */
  @Query("select g from ModifierGroup g join g.choices c where c.id = :choiceId")
  Optional<ModifierGroup> findByChoice(UUID choiceId);

  /**
   * The choices of the groups that have any chili, archived ones too: an order keeps its choice.
   *
   * @return the choices
   */
  @Query(
      """
      select new dev.manish.dishpatch.menu.SpiceChoices$Choice(
               c.id, c.name, cast(c.spiceLevel as integer),
               c.archivedAt is null and g.archivedAt is null)
        from ModifierGroup g join g.choices c
       where exists (select 1 from ModifierChoice hot where hot.group = g and hot.spiceLevel > 0)
      """)
  @BoundedResult("the spice levels on a menu, a handful")
  List<SpiceChoices.Choice> findSpicy();

  /**
   * Counts the rows of one location's menu that are not archived, for the menu caps (KAN-267).
   *
   * @param locationId the location
   * @return the count
   */
  long countByLocationIdAndArchivedAtIsNull(UUID locationId);

  /**
   * Counts the brand-wide rows that are not archived, for the menu caps (KAN-267).
   *
   * @return the count
   */
  long countByLocationIdIsNullAndArchivedAtIsNull();

  /**
   * The active modifier groups a location's items may offer, the shared ones and the location's
   * own, with their choices loaded in the same query.
   *
   * @param locationId the location
   * @return the groups, by name
   */
  @Query(
      """
      select g from ModifierGroup g left join fetch g.choices
       where (g.locationId is null or g.locationId = :locationId) and g.archivedAt is null
       order by g.name, g.id
      """)
  @BoundedResult("a menu has tens of modifier groups")
  List<ModifierGroup> findShownAt(UUID locationId);
}
