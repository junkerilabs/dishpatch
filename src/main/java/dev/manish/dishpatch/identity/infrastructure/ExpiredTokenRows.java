package dev.manish.dishpatch.identity.infrastructure;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Deletes expired refresh and password reset token rows across every tenant, for the nightly
 * cleanup. Plain SQL on purpose: the token repositories are tenant-filtered and refuse to run with
 * no tenant bound, while this job belongs to no tenant and touches no row that is still usable. The
 * PostgreSQL driver binds {@code OffsetDateTime}, not {@code Instant}, so the cutoff is passed as
 * UTC.
 */
@Component
public class ExpiredTokenRows {

  private final JdbcClient jdbc;

  /**
   * Deletes expired token rows.
   *
   * @param jdbc runs the deletes
   */
  ExpiredTokenRows(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Deletes refresh tokens that expired before the cutoff, in every tenant.
   *
   * @param cutoff tokens that expired before this time are deleted
   * @return the number of rows deleted
   */
  public int deleteRefreshTokensExpiredBefore(Instant cutoff) {
    return jdbc.sql("DELETE FROM refresh_tokens WHERE expires_at < ?")
        .param(OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC))
        .update();
  }

  /**
   * Deletes password reset tokens that expired before the cutoff, in every tenant.
   *
   * @param cutoff tokens that expired before this time are deleted
   * @return the number of rows deleted
   */
  public int deleteResetTokensExpiredBefore(Instant cutoff) {
    return jdbc.sql("DELETE FROM password_reset_tokens WHERE expires_at < ?")
        .param(OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC))
        .update();
  }
}
