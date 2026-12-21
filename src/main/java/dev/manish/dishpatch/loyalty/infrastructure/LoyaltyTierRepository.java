package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.loyalty.domain.LoyaltyTier;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Reads and saves the current tenant's loyalty tiers. */
public interface LoyaltyTierRepository extends Repository<LoyaltyTier, UUID> {

  /**
   * Saves a new or changed tier and writes it at once, so a duplicate name or threshold fails here.
   *
   * @param tier the tier
   * @return the saved tier
   */
  LoyaltyTier saveAndFlush(LoyaltyTier tier);

  /**
   * Finds a tier by id.
   *
   * @param id the tier's id
   * @return the tier, or empty when the current tenant has none with that id
   */
  Optional<LoyaltyTier> findById(UUID id);
}
