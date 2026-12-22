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
   * reaches the threshold. Each further wrong password after a lock runs out doubles the next lock,
   * up to the maximum. A wrong password while the account is still locked changes nothing, so
   * guessing during a lock neither counts nor stretches it (KAN-239).
   *
   * @param email the email, already normalized
   * @param now the time of the attempt
   * @param threshold the count at which the first lock starts
   * @param firstLock how long the first lock lasts
   * @param maxLock the longest lock
   * @return the account's count of wrong passwords after this one, or empty when the current tenant
   *     has no such account or the account is still locked
   */
  public Optional<Integer> recordFailure(
      String email, Instant now, int threshold, Duration firstLock, Duration maxLock) {
    return jdbc.sql(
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
              AND (locked_until IS NULL OR locked_until <= CAST(:now AS timestamptz))
            RETURNING failed_login_count
            """)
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
