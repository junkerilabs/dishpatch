package dev.manish.dishpatch.location.infrastructure;

import dev.manish.dishpatch.location.domain.Location;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.repository.Repository;

/** Reads, saves and archives the current tenant's locations. Archived locations are never read. */
public interface LocationRepository extends Repository<Location, UUID> {

  /**
   * Saves a new or changed location with its weekly hours.
   *
   * @param location the location
   * @return the saved location
   */
  Location save(Location location);

  /**
   * Saves a location and writes the change now, so the returned location carries the version the
   * row has after the update.
   *
   * @param location the location
   * @return the saved location
   */
  Location saveAndFlush(Location location);

  /**
   * Finds a location with its weekly hours in the same query.
   *
   * @param id the location id
   * @return the location, or empty when the tenant has no such location or it is archived
   */
  @EntityGraph(attributePaths = "hours")
  Optional<Location> findById(UUID id);

  /**
   * Finds a location and locks its row until the transaction ends, so per-location limits are
   * counted by one writer at a time.
   *
   * @param id the location id
   * @return the location, or empty when the tenant has no such location or it is archived
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<Location> findLockedById(UUID id);

  /**
   * Tells whether the tenant has a location that is not archived.
   *
   * @param id the location id
   * @return whether it exists and is active
   */
  boolean existsById(UUID id);

  /**
   * Finds a location by its URL name, with its weekly hours.
   *
   * @param slug the slug, in lower case
   * @return the location, or empty when the tenant has no such location or it is archived
   */
  @EntityGraph(attributePaths = "hours")
  Optional<Location> findBySlug(String slug);

  /**
   * Reads a page of the tenant's locations. Their weekly hours load in one batch when first read
   * (the collection's batch size), not one query per location.
   *
   * @param pageable the page and sort
   * @return the page
   */
  Page<Location> findAllBy(Pageable pageable);

  /**
   * Reads a page of the given locations of the tenant, as {@link #findAllBy} does.
   *
   * @param ids the locations
   * @param pageable the page and sort
   * @return the page
   */
  Page<Location> findAllByIdIn(Collection<UUID> ids, Pageable pageable);

  /**
   * Archives a location. Hibernate's soft delete sets {@code archived_at} instead of removing the
   * row.
   *
   * @param location the location
   */
  void delete(Location location);
}
