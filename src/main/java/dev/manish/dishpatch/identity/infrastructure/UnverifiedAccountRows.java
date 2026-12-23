package dev.manish.dishpatch.identity.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Deletes customer accounts whose owner never confirmed the email (KAN-241), across every tenant,
 * for the nightly cleanup. Plain SQL through {@link TenantJdbc#acrossTenants(String)}, as {@link
 * ExpiredTokenRows} does, because the job belongs to no tenant.
 *
 * <p>Only an account that is a customer and nothing else, was never invited and was created before
 * the cutoff goes. An account that any order, loyalty or coupon record points to is kept, because
 * those records must not lose their customer; the database would refuse the delete anyway. Its
 * roles, sessions, links, saved addresses and pending email changes go with it. The same records
 * stop an invitation from taking such an account over.
 */
@Component
public class UnverifiedAccountRows {

  /** Records that must keep their customer: orders, refunds, coupons and loyalty rows. */
  private static final String REFERENCED =
      """
      EXISTS (SELECT 1 FROM orders o
              WHERE o.tenant_id = u.tenant_id AND o.customer_id = u.id)
        OR EXISTS (SELECT 1 FROM order_status_history h
                   WHERE h.tenant_id = u.tenant_id AND h.changed_by = u.id)
        OR EXISTS (SELECT 1 FROM refunds f
                   WHERE f.tenant_id = u.tenant_id AND f.requested_by = u.id)
        OR EXISTS (SELECT 1 FROM coupon_redemptions c
                   WHERE c.tenant_id = u.tenant_id AND c.customer_id = u.id)
        OR EXISTS (SELECT 1 FROM loyalty_members m
                   WHERE m.tenant_id = u.tenant_id AND m.user_id = u.id)
        OR EXISTS (SELECT 1 FROM loyalty_campaigns lc
                   WHERE lc.tenant_id = u.tenant_id AND lc.created_by = u.id)
        OR EXISTS (SELECT 1 FROM loyalty_ledger_entries le
                   WHERE le.tenant_id = u.tenant_id AND le.created_by = u.id)
        OR EXISTS (SELECT 1 FROM loyalty_tier_changes lt
                   WHERE lt.tenant_id = u.tenant_id AND lt.created_by = u.id)
      """;

  private static final String DELETE_UNVERIFIED_CUSTOMERS =
      """
      DELETE FROM users u
      WHERE u.email_verified_at IS NULL
        AND u.invited_at IS NULL
        AND u.created_at < ?
        AND NOT EXISTS (SELECT 1 FROM user_roles r
                        WHERE r.tenant_id = u.tenant_id AND r.user_id = u.id
                          AND r.role <> 'CUSTOMER')
        AND NOT (%s)
      """
          .formatted(REFERENCED);

  private static final String COUNT_WITH_CUSTOMER_DATA =
      """
      SELECT COUNT(*) FROM users u
      WHERE u.tenant_id = :tenantId
        AND u.id = :userId
        AND (%s
          OR EXISTS (SELECT 1 FROM customer_addresses a
                     WHERE a.tenant_id = u.tenant_id AND a.user_id = u.id))
      """
          .formatted(REFERENCED);

  private final TenantJdbc jdbc;

  /**
   * Deletes unconfirmed customer accounts.
   *
   * @param jdbc runs the delete
   */
  UnverifiedAccountRows(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Deletes the unconfirmed customer accounts created before the cutoff, in every tenant.
   *
   * @param cutoff accounts created before this time are deleted
   * @return the number of accounts deleted
   */
  public int deleteUnverifiedCustomersCreatedBefore(Instant cutoff) {
    return jdbc.acrossTenants(DELETE_UNVERIFIED_CUSTOMERS)
        .param(OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC))
        .update();
  }

  /**
   * Whether an account already holds anything of a customer's: an order, refund, coupon, loyalty
   * record or saved address, in the bound tenant. Such an account is not handed to someone else.
   *
   * @param userId the account
   * @return true when any such record exists
   */
  public boolean hasCustomerData(UUID userId) {
    return jdbc.sql(COUNT_WITH_CUSTOMER_DATA).param("userId", userId).query(Long.class).single()
        > 0;
  }
}
