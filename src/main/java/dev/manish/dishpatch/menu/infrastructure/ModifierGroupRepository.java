package dev.manish.dishpatch.menu.infrastructure;

import dev.manish.dishpatch.menu.domain.ModifierGroup;
import java.util.Optional;
import java.util.UUID;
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
   * Finds a row of the current tenant.
   *
   * @param id the id
   * @return the row, or empty when the tenant has no such row
   */
  Optional<ModifierGroup> findById(UUID id);
}
