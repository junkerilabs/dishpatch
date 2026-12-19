package dev.manish.dishpatch.coupon.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Counts the uses of a coupon that orders hold. */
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
}
