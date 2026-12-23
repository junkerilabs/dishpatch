package dev.manish.dishpatch.loyalty.infrastructure;

import dev.manish.dishpatch.loyalty.domain.LoyaltyTier;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Lock;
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

  /**
   * Finds a tier by id and locks its row until the transaction ends, so switching a tier off or
   * archiving it and pointing a reward or campaign at it take turns (KAN-263).
   *
   * @param id the tier's id
   * @return the tier, or empty when the current tenant has none with that id
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<LoyaltyTier> findLockedById(UUID id);

  /**
   * A page of the tiers that are not archived.
   *
   * @param pageable the page and its sort
   * @return the tiers
   */
  Page<LoyaltyTier> findByArchivedAtIsNull(Pageable pageable);

  /**
   * A page of every tier, archived ones included.
   *
   * @param pageable the page and its sort
   * @return the tiers
   */
  Page<LoyaltyTier> findAllBy(Pageable pageable);

  /**
   * The tiers members can reach: switched on and not archived.
   *
   * @return the tiers, in no particular order
   */
  @BoundedResult("a program has at most LoyaltyTiers.MAX_TIERS tiers that are not archived")
  List<LoyaltyTier> findByArchivedAtIsNullAndActiveTrue();

  /**
   * Counts the tiers that are not archived.
   *
   * @return the count
   */
  long countByArchivedAtIsNull();
}
