package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Counts wrong passwords and locks accounts, each in one UPDATE so concurrent attempts all count.
 * JPA has no atomic increment with a computed lock time, so this is raw SQL through {@link
 * TenantJdbc}, which binds the current tenant. The PostgreSQL driver binds {@code OffsetDateTime},
 * not {@code Instant}, so times are passed as UTC.
 */
@Component
public class SignInLockouts {

  /**
   * The lock after one more wrong password: none below the threshold, then the first lock doubling
   * with each further one, up to the longest. Shared with the operators' lockout.
   */
  static final String NEXT_LOCKED_UNTIL =
      """
      CASE
          WHEN failed_login_count + 1 >= :threshold THEN
              CAST(:now AS timestamptz) + make_interval(secs => least(
                  CAST(:maxLockSeconds AS double precision),
                  :firstLockSeconds * power(2, least(failed_login_count + 1 - :threshold, 30))))
          ELSE locked_until
      END\
      """;

  private final TenantJdbc jdbc;

  /**
   * Creates the lockout writer.
   *
   * @param jdbc runs the updates for the current tenant
   */
  SignInLockouts(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Counts a wrong password for the account a sign-in named, and locks the account once the count
   * reaches the threshold. Each further wrong password doubles the lock, up to the maximum.
   *
   * @param email the email, already normalized
   * @param now the time of the attempt
   * @param threshold the count at which the first lock starts
   * @param firstLock how long the first lock lasts
   * @param maxLock the longest lock
   * @return the account's count of wrong passwords after this one, or empty when the current tenant
   *     has no such account
   */
  public Optional<Integer> recordFailure(
      String email, Instant now, int threshold, Duration firstLock, Duration maxLock) {
    return jdbc.sql(
            """
            UPDATE users
            SET failed_login_count = failed_login_count + 1,
                locked_until = %s
            WHERE tenant_id = :tenantId AND email = :email
            RETURNING failed_login_count
            """
                .formatted(NEXT_LOCKED_UNTIL))
        .param("email", email)
        .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
        .param("threshold", threshold)
        .param("firstLockSeconds", firstLock.toSeconds())
        .param("maxLockSeconds", maxLock.toSeconds())
        .query(Integer.class)
        .optional();
  }

  /**
   * Clears the count and any lock after a successful sign-in. Leaves the row alone when there is
   * nothing to clear, so most sign-ins write nothing.
   *
   * @param userId the user who signed in
   * @return 1 when something was cleared, otherwise 0
   */
  public int clear(UUID userId) {
    return jdbc.sql(
            """
            UPDATE users SET failed_login_count = 0, locked_until = NULL
            WHERE tenant_id = :tenantId AND id = :id
              AND (failed_login_count > 0 OR locked_until IS NOT NULL)
            """)
        .param("id", userId)
        .update();
  }
}
