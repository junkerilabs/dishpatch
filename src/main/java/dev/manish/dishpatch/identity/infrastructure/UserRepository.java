package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.domain.UserStatus;
import dev.manish.dishpatch.shared.persistence.BoundedResult;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** Reads and saves users. */
public interface UserRepository extends Repository<User, UUID> {

  /**
   * Saves a new or changed user with their roles.
   *
   * @param user the user
   * @return the saved user
   */
  User save(User user);

  /**
   * Saves a user and writes the change to the database now, so the returned user carries the
   * version the row has after the update.
   *
   * @param user the user
   * @return the saved user
   */
  User saveAndFlush(User user);

  /**
   * Finds a user by id.
   *
   * @param id the user id
   * @return the user, or empty when there is none
   */
  Optional<User> findById(UUID id);

  /**
   * Whether the current tenant has a user with this id.
   *
   * @param id the user id
   * @return true when there is one
   */
  boolean existsById(UUID id);

  /**
   * Finds a user with a given status, such as one who may still sign in.
   *
   * @param id the user id
   * @param status the status the user must have
   * @return the user, or empty when there is none with that id and status
   */
  Optional<User> findByIdAndStatus(UUID id, UserStatus status);

  /**
   * Finds users by id, except those who deleted their account.
   *
   * @param ids the user ids
   * @return the users found, in no particular order
   */
  @BoundedResult("one row for each id asked for, at most a page of orders or a year's team")
  List<User> findByIdInAndDeletedAtIsNull(Collection<UUID> ids);

  /**
   * Finds a user with their roles, for issuing a new access token outside a transaction.
   *
   * @param id the user id
   * @return the user with roles loaded, or empty when no user in this tenant has that id
   */
  @EntityGraph(attributePaths = "roles")
  Optional<User> findWithRolesById(UUID id);

  /**
   * Locks a user's row until the transaction ends. Deleting a user locks its row and then its
   * tokens, so code that changes a user's tokens takes this lock first and the two wait on each
   * other in the same order instead of deadlocking. Code that counts and then writes rows for one
   * user, such as the password reset email cap, takes this lock first so concurrent requests for
   * the same account run one after the other.
   *
   * <p>It returns the id, not the user, so the caller can load the user after the lock or after
   * changes that bypass the entity, such as clearing a sign-in lock.
   *
   * @param id the user id
   * @return the id, or empty when the current tenant has no such user
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select u.id from User u where u.id = :id")
  Optional<UUID> lockById(@Param("id") UUID id);

  /**
   * Finds the account a sign-in names, fetching its roles in the same query.
   *
   * @param email the email, already passed through {@link User#normalizeEmail}
   * @return the user, or empty when the current tenant has no such account
   */
  @EntityGraph(attributePaths = "roles")
  Optional<User> findByEmail(String email);

  /**
   * How many active owners the restaurant has, for the last-owner guard.
   *
   * @return the count
   */
  @Query(
      """
      select count(distinct u) from User u join u.roles r
      where r.role = dev.manish.dishpatch.identity.domain.Role.OWNER
        and u.status = dev.manish.dishpatch.identity.domain.UserStatus.ACTIVE
      """)
  long countActiveOwners();

  /**
   * The restaurant's active owners, to tell them about the restaurant's account.
   *
   * @return the active owners' ids, in id order
   */
  @BoundedResult("a restaurant has a handful of owners")
  @Query(
      """
      select distinct u.id from User u join u.roles r
      where r.role = dev.manish.dishpatch.identity.domain.Role.OWNER
        and u.status = dev.manish.dishpatch.identity.domain.UserStatus.ACTIVE
      order by u.id
      """)
  List<UUID> findActiveOwnerIds();

  /**
   * Locks the rows of the restaurant's active owners until the transaction ends, in id order so two
   * callers never wait on each other. The last-owner guard takes this lock before {@link
   * #countActiveOwners()}, so two owners demoting or disabling each other run one after the other.
   *
   * <p>It returns ids, not users: the caller and the target are already loaded, and a locked read
   * of a row another transaction changed meanwhile would clash with those copies.
   *
   * @return the active owners' ids
   */
  @BoundedResult("a restaurant has a handful of owners")
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      """
      select u.id from User u join u.roles r
      where r.role = dev.manish.dishpatch.identity.domain.Role.OWNER
        and u.status = dev.manish.dishpatch.identity.domain.UserStatus.ACTIVE
      order by u.id
      """)
  List<UUID> lockActiveOwners();

  /**
   * A page of users matching the staff list's filters. A filter passed as null matches everyone.
   *
   * @param role only users holding this role
   * @param status only users in this status
   * @param pattern a lower-case {@code LIKE} pattern, with {@code \\} as the escape, that the name
   *     or email must match
   * @param invited only users whose invitation is pending ({@code true}) or not ({@code false})
   * @param everyone whether the caller sees every user; otherwise only owners, and the staff and
   *     managers who work at one of {@code locationIds} or have no location yet
   * @param locationIds the caller's locations, used when {@code everyone} is off
   * @param pageable the page and sort
   * @return the page
   */
  @Query(
      """
      select u from User u
      where (:status is null or u.status = :status)
        and (:role is null
          or exists (select r from UserRole r where r.user = u and r.role = :role))
        and (:pattern is null
          or lower(u.name) like :pattern escape '\\'
          or u.email like :pattern escape '\\')
        and (:invited is null
          or (:invited = true and u.invitedAt is not null)
          or (:invited = false and u.invitedAt is null))
        and (:everyone = true
          or exists (select o from UserRole o where o.user = u
            and o.role = dev.manish.dishpatch.identity.domain.Role.OWNER)
          or (exists (select s from UserRole s where s.user = u
              and s.role <> dev.manish.dishpatch.identity.domain.Role.CUSTOMER)
            and (not exists (select a from UserLocation a where a.userId = u.id)
              or exists (select w from UserLocation w
                where w.userId = u.id and w.locationId in :locationIds))))
      """)
  Page<User> search(
      @Param("role") Role role,
      @Param("status") UserStatus status,
      @Param("pattern") String pattern,
      @Param("invited") Boolean invited,
      @Param("everyone") boolean everyone,
      @Param("locationIds") Collection<UUID> locationIds,
      Pageable pageable);

  /**
   * Deletes a user, such as an invitation that was never taken up.
   *
   * @param user the user
   */
  void delete(User user);

  /**
   * The token version of an active user, read on every authenticated request (KAN-249), so only the
   * two columns the check needs are loaded.
   *
   * @param id the user
   * @return the version, or empty for a missing or inactive user
   */
  @Query(
      """
      select u.tokenVersion from User u
      where u.id = :id and u.status = dev.manish.dishpatch.identity.domain.UserStatus.ACTIVE\
      """)
  Optional<Long> findActiveTokenVersion(@Param("id") UUID id);

  /**
   * Everyone who works at a location: its active staff and managers, and the active owners.
   *
   * @param locationId the location
   * @return the people, by name
   */
  @BoundedResult("the people who work at one location")
  @Query(
      """
      select u from User u
      where u.status = dev.manish.dishpatch.identity.domain.UserStatus.ACTIVE
        and (exists (select o from UserRole o where o.user = u
            and o.role = dev.manish.dishpatch.identity.domain.Role.OWNER)
          or (exists (select w from UserLocation w
              where w.userId = u.id and w.locationId = :locationId)
            and exists (select s from UserRole s where s.user = u
              and s.role <> dev.manish.dishpatch.identity.domain.Role.CUSTOMER)))
      order by u.name, u.id
      """)
  List<User> findStaffAt(@Param("locationId") UUID locationId);
}
