package dev.manish.dishpatch.platform.infrastructure;

import dev.manish.dishpatch.platform.domain.SiteDesign;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** Reads and saves the current tenant's website design: one row per tenant. */
public interface SiteDesignRepository extends Repository<SiteDesign, UUID> {

  /**
   * Saves a new or changed design.
   *
   * @param design the design
   * @return the saved design
   */
  SiteDesign saveAndFlush(SiteDesign design);

  /**
   * The current tenant's design.
   *
   * @return the design, or empty when nobody changed the default yet
   */
  @Query("select d from SiteDesign d")
  Optional<SiteDesign> findCurrent();
}
