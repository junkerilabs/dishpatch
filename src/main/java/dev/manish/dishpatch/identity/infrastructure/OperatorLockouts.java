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
 * Platform operators' sign-in lockout (KAN-155), kept in single statements like tenant users'
 * lockout so two parallel attempts cannot lose a count. The backoff is the same; the limits come
 * from the operators' stricter settings. Operators belong to no tenant, so the statements run with
 * no tenant bound, as operator sign-in does.
 */
@Component
public class OperatorLockouts {

  private final TenantJdbc jdbc;

  /**
   * Creates the lockout writer.
   *
   * @param jdbc runs the updates, outside any tenant
   */
  OperatorLockouts(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Counts a wrong password for the operator a sign-in named, and locks the account once the count
   * reaches the threshold.
   *
   * @param email the email, already normalized
   * @param now the time of the attempt
   * @param threshold the count at which the first lock starts
   * @param firstLock how long the first lock lasts
   * @param maxLock the longest lock
   * @return the count of wrong passwords after this one, or empty when no operator has the email
   */
  public Optional<Integer> recordFailure(
      String email, Instant now, int threshold, Duration firstLock, Duration maxLock) {
    return jdbc.acrossTenants(
            """
            UPDATE platform_operators
            SET failed_login_count = failed_login_count + 1,
                locked_until = %s
            WHERE email = :email
            RETURNING failed_login_count
            """
                .formatted(SignInLockouts.NEXT_LOCKED_UNTIL))
        .param("email", email)
        .param("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC))
        .param("threshold", threshold)
        .param("firstLockSeconds", firstLock.toSeconds())
        .param("maxLockSeconds", maxLock.toSeconds())
        .query(Integer.class)
        .optional();
  }

  /**
   * Clears the count and any lock after a successful sign-in.
   *
   * @param operatorId the operator
   * @return the rows changed: 1 when there was something to clear, otherwise 0
   */
  public int clear(UUID operatorId) {
    return jdbc.acrossTenants(
            """
            UPDATE platform_operators SET failed_login_count = 0, locked_until = NULL
            WHERE id = :id AND (failed_login_count > 0 OR locked_until IS NOT NULL)
            """)
        .param("id", operatorId)
        .update();
  }
}
