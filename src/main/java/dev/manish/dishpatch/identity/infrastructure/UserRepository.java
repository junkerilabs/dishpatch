package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.identity.domain.User;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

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
   * Finds a user by id.
   *
   * @param id the user id
   * @return the user, or empty when there is none
   */
  Optional<User> findById(UUID id);

  /**
   * Finds the account a sign-in names, fetching its roles in the same query.
   *
   * @param email the email, already passed through {@link User#normalizeEmail}
   * @return the user, or empty when the current tenant has no such account
   */
  @EntityGraph(attributePaths = "roles")
  Optional<User> findByEmail(String email);

  /**
   * Counts a wrong password for the account a sign-in named, and locks the account once the count
   * reaches the threshold. Each further wrong password doubles the lock, up to the maximum. One
   * statement, so concurrent attempts each count. Native SQL is not tenant-filtered, so the tenant
   * is passed in.
   *
   * @param tenantId the tenant signed in to
   * @param email the email, already passed through {@link User#normalizeEmail}
   * @param now the time of the attempt
   * @param threshold the count at which the first lock starts
   * @param firstLockSeconds how long the first lock lasts
   * @param maxLockSeconds the longest lock
   * @return 1 when the account exists, 0 when it does not
   */
  @Modifying
  @Query(
      nativeQuery = true,
      value =
          """
          UPDATE users
          SET failed_login_count = failed_login_count + 1,
              locked_until = CASE
                  WHEN failed_login_count + 1 >= :threshold THEN
                      CAST(:now AS timestamptz) + make_interval(secs => least(
                          CAST(:maxLockSeconds AS double precision),
                          :firstLockSeconds * power(2, least(failed_login_count + 1 - :threshold, 30))))
                  ELSE locked_until
              END
          WHERE tenant_id = :tenantId AND email = :email
          """)
  int recordFailedLogin(
      UUID tenantId,
      String email,
      Instant now,
      int threshold,
      long firstLockSeconds,
      long maxLockSeconds);

  /**
   * Clears the failed sign-in count and any lock after a successful sign-in. Leaves the row alone
   * when there is nothing to clear, so most sign-ins write nothing.
   *
   * @param tenantId the tenant signed in to
   * @param id the user who signed in
   * @return 1 when something was cleared, otherwise 0
   */
  @Modifying
  @Query(
      nativeQuery = true,
      value =
          """
          UPDATE users SET failed_login_count = 0, locked_until = NULL
          WHERE tenant_id = :tenantId AND id = :id AND (failed_login_count > 0 OR locked_until IS NOT NULL)
          """)
  int clearFailedLogins(UUID tenantId, UUID id);
}
