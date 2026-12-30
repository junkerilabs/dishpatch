package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.springframework.stereotype.Component;

/**
 * Deletes expired refresh token, password reset token and email change rows across every tenant,
 * for the nightly cleanup. Plain SQL through {@link TenantJdbc#acrossTenants(String)} on purpose:
 * the token repositories are tenant-filtered and refuse to run with no tenant bound, while this job
 * belongs to no tenant and touches no row that is still usable. The PostgreSQL driver binds {@code
 * OffsetDateTime}, not {@code Instant}, so the cutoff is passed as UTC.
 */
@Component
public class ExpiredTokenRows {

  private final TenantJdbc jdbc;

  /**
   * Deletes expired token rows.
   *
   * @param jdbc runs the deletes
   */
  ExpiredTokenRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Deletes refresh tokens that expired before the cutoff, in every tenant.
   *
   * @param cutoff tokens that expired before this time are deleted
   * @return the number of rows deleted
   */
  public int deleteRefreshTokensExpiredBefore(Instant cutoff) {
    return jdbc.acrossTenants("DELETE FROM refresh_tokens WHERE expires_at < ?")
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
    return jdbc.acrossTenants("DELETE FROM password_reset_tokens WHERE expires_at < ?")
        .param(OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC))
        .update();
  }

  /**
   * Deletes email change requests that expired before the cutoff, in every tenant.
   *
   * @param cutoff requests that expired before this time are deleted
   * @return the number of rows deleted
   */
  public int deleteEmailChangesExpiredBefore(Instant cutoff) {
    return jdbc.acrossTenants("DELETE FROM email_changes WHERE expires_at < ?")
        .param(OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC))
        .update();
  }

  /**
   * Deletes platform operators' refresh tokens that expired before the cutoff.
   *
   * @param cutoff rows that expired before this are deleted
   * @return how many were deleted
   */
  public int deleteOperatorRefreshTokensExpiredBefore(Instant cutoff) {
    return jdbc.acrossTenants("DELETE FROM operator_refresh_tokens WHERE expires_at < ?")
        .param(OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC))
        .update();
  }

  /**
   * Deletes platform operators' password-step attempts that expired before the cutoff (KAN-245).
   *
   * @param cutoff rows that expired before this are deleted
   * @return how many were deleted
   */
  public int deleteOperatorPasswordStepsExpiredBefore(Instant cutoff) {
    return jdbc.acrossTenants("DELETE FROM operator_password_steps WHERE expires_at < ?")
        .param(OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC))
        .update();
  }

  /**
   * Deletes attempts to add or use a passkey that nobody finished, in every tenant (KAN-190).
   *
   * @param cutoff attempts that expired before this time are deleted
   * @return how many were deleted
   */
  public int deletePasskeyCeremoniesExpiredBefore(Instant cutoff) {
    return jdbc.acrossTenants("DELETE FROM passkey_ceremonies WHERE expires_at < ?")
        .param(OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC))
        .update();
  }

  /**
   * Deletes password reset email requests older than the cutoff, in every tenant. They only count
   * toward the hourly cap (KAN-251).
   *
   * @param cutoff requests created before this time are deleted
   * @return how many were deleted
   */
  public int deleteResetEmailRequestsBefore(Instant cutoff) {
    return jdbc.acrossTenants("DELETE FROM password_reset_email_requests WHERE created_at < ?")
        .param(OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC))
        .update();
  }

  /**
   * Deletes codes that nobody paired a device with, in every tenant (KAN-386).
   *
   * @param cutoff codes that expired before this time are deleted
   * @return how many were deleted
   */
  public int deleteDevicePairingCodesExpiredBefore(Instant cutoff) {
    return jdbc.acrossTenants("DELETE FROM device_pairing_codes WHERE expires_at < ?")
        .param(OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC))
        .update();
  }
}
