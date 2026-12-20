package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.UserLocation;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Reads and writes the current tenant's location assignments. */
public interface UserLocationRepository extends Repository<UserLocation, UUID> {

  /**
   * Saves an assignment and writes it now, so a missing location fails here.
   *
   * @param assignment the assignment
   * @return the saved assignment
   */
  UserLocation saveAndFlush(UserLocation assignment);

  /**
   * Finds one assignment.
   *
   * @param userId the user
   * @param locationId the location
   * @return the assignment, or empty when the user does not have the location
   */
  Optional<UserLocation> findByUserIdAndLocationId(UUID userId, UUID locationId);

  /**
   * Removes an assignment.
   *
   * @param assignment the assignment
   */
  void delete(UserLocation assignment);

  /**
   * A user's locations.
   *
   * @param userId the user
   * @return the assignments
   */
  @BoundedResult("one row per location the tenant runs, a handful for one restaurant business")
  List<UserLocation> findByUserIdOrderByLocationId(UUID userId);

  /**
   * The people who work at a location, by name. The tenant filter applies to both tables.
   *
   * @param locationId the location
   * @param pageable the page; its sort is ignored, since the order is fixed by name
   * @return one page of the people
   */
  @Query(
      value =
          """
          select u.id as userId, u.name as name, u.email as email from UserLocation ul, User u
          where u.id = ul.userId and ul.locationId = :locationId order by u.name, u.id\
          """,
      countQuery = "select count(ul) from UserLocation ul where ul.locationId = :locationId")
  Page<LocationMember> findMembers(@Param("locationId") UUID locationId, Pageable pageable);

  /** One person who works at a location. */
  interface LocationMember {

    /**
     * The user.
     *
     * @return the user id
     */
    UUID getUserId();

    /**
     * The name people read.
     *
     * @return the name
     */
    String getName();

    /**
     * The sign-in email.
     *
     * @return the email
     */
    String getEmail();
  }
}
