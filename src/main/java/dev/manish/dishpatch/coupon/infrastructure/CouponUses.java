package dev.manish.dishpatch.coupon.infrastructure;

import dev.manish.dishpatch.coupon.domain.CouponStats;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Counts and moves the uses of a coupon that orders hold. The counter changes with one conditional
 * statement each, so concurrent checkouts can never take more uses than a coupon allows (KAN-103).
 */
@Component
public class CouponUses {

  private final TenantJdbc jdbc;

  /**
   * Creates the counter.
   *
   * @param jdbc runs the count in the current tenant
   */
  public CouponUses(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The uses a customer holds on a coupon: reserved by an unpaid order or kept by a paid one.
   *
   * @param couponId the coupon
   * @param customerId the customer
   * @return the count
   */
  public int byCustomer(UUID couponId, UUID customerId) {
    return jdbc.sql(
            """
            select count(*) from coupon_redemptions
             where tenant_id = :tenantId
               and coupon_id = :couponId
               and customer_id = :customerId
               and status in ('RESERVED', 'USED')
            """)
        .param("couponId", couponId)
        .param("customerId", customerId)
        .query(Integer.class)
        .single();
  }

  /**
   * Whether another order of a customer holds a use of any first-order coupon. Checkouts of one
   * customer that ask take turns until their transactions end, so the second one sees the use that
   * the first one saved.
   *
   * @param customerId the customer
   * @param orderId the order that wants to use one
   * @return true when the customer already spent their first order
   */
  public boolean hasFirstOrderCoupon(UUID customerId, UUID orderId) {
    // PostgreSQL's own lock on a name, since the users table belongs to the identity module.
    jdbc.sql(
            """
            select pg_advisory_xact_lock(
                       hashtextextended('first-order-coupon ' || user_id::text, 0))
              from identity_user_directory
             where tenant_id = :tenantId and user_id = :customerId
            """)
        .param("customerId", customerId)
        .query((row, number) -> true)
        .optional();
    return jdbc.sql(
            """
            select exists (
                select 1
                  from coupon_redemptions r
                  join coupons c on c.tenant_id = r.tenant_id and c.id = r.coupon_id
                 where r.tenant_id = :tenantId
                   and r.customer_id = :customerId
                   and r.order_id <> :orderId
                   and r.status in ('RESERVED', 'USED')
                   and c.first_order_only)
            """)
        .param("customerId", customerId)
        .param("orderId", orderId)
        .query(Boolean.class)
        .single();
  }

  /**
   * Takes one use of a coupon if one is left and nobody changed the coupon since it was checked.
   * The statement locks the coupon's row until the transaction ends, so concurrent checkouts of the
   * same coupon wait for each other.
   *
   * @param couponId the coupon
   * @param version the coupon's version when it was checked; a use taken does not raise it
   * @return true when a use was taken; false when the coupon is changed, archived, used up or not
   *     there
   */
  public boolean take(UUID couponId, long version) {
    return jdbc.sql(
                """
                update coupons set uses_count = uses_count + 1
                 where tenant_id = :tenantId
                   and id = :couponId
                   and version = :version
                   and archived_at is null
                   and (max_uses is null or uses_count < max_uses)
                """)
            .param("couponId", couponId)
            .param("version", version)
            .update()
        == 1;
  }

  /**
   * Gives one use of a coupon back.
   *
   * @param couponId the coupon
   */
  public void giveBack(UUID couponId) {
    jdbc.sql(
            """
            update coupons set uses_count = uses_count - 1
             where tenant_id = :tenantId and id = :couponId and uses_count > 0
            """)
        .param("couponId", couponId)
        .update();
  }

  /**
   * How a coupon has been used, added up in the database.
   *
   * @param couponId the coupon
   * @return the counts by status and the discount kept by paid orders, per currency
   */
  public CouponStats stats(UUID couponId) {
    CouponStats counts =
        jdbc.sql(
                """
                select coalesce(sum(case when status = 'RESERVED' then 1 else 0 end), 0) as held,
                       coalesce(sum(case when status = 'USED' then 1 else 0 end), 0) as used,
                       coalesce(sum(case when status = 'RELEASED' then 1 else 0 end), 0) as released
                  from coupon_redemptions
                 where tenant_id = :tenantId and coupon_id = :couponId
                """)
            .param("couponId", couponId)
            .query((row, n) ->
                new CouponStats(
                    row.getLong("held"), row.getLong("used"), row.getLong("released"), List.of()))
            .single();
    List<Money> discounts =
        jdbc.sql(
                """
                select currency, sum(discount) as total
                  from coupon_redemptions
                 where tenant_id = :tenantId and coupon_id = :couponId and status = 'USED'
                 group by currency
                 order by currency
                """)
            .param("couponId", couponId)
            .query((row, n) ->
                new Money(
                    row.getBigDecimal("total"), Currency.getInstance(row.getString("currency"))))
            .list();
    return new CouponStats(counts.held(), counts.used(), counts.released(), discounts);
  }
}
