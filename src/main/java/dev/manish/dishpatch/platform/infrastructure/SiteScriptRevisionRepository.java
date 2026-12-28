package dev.manish.dishpatch.platform.infrastructure;

import dev.manish.dishpatch.platform.domain.SiteScriptRevision;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Keeps and reads the current tenant's scripts as they were saved (KAN-346). */
public interface SiteScriptRevisionRepository extends Repository<SiteScriptRevision, UUID> {

  /**
   * Keeps one.
   *
   * @param revision the script as saved
   * @return the saved row, with its id
   */
  SiteScriptRevision save(SiteScriptRevision revision);

  /**
   * Finds one.
   *
   * @param id its id
   * @return the row, or empty when the tenant has none with that id
   */
  Optional<SiteScriptRevision> findById(UUID id);
}
