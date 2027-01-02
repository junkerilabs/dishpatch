package dev.manish.dishpatch.coupon.infrastructure;

import dev.manish.dishpatch.shared.tenancy.TenantJdbc;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

/** The codes that were given to one guest (KAN-515), for their export and deletion. */
@Component
public class GuestCoupons {

  private final TenantJdbc jdbc;

  /**
   * Creates the reader.
   *
   * @param jdbc runs the SQL in the current tenant
   */
  GuestCoupons(TenantJdbc jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * A guest's codes, newest first.
   *
   * @param email their address, in any case
   * @return the codes with when they work
   */
  public List<Map<String, Object>> of(String email) {
    return jdbc.sql(
            """
            select code as "code", description as "reason", valid_from as "from",
                   valid_until as "until", uses_count as "used"
              from coupons
             where tenant_id = :tenantId and guest_email = :email
             order by created_at desc, id desc
             fetch first 1000 rows only
            """)
        .param("email", email.toLowerCase(Locale.ROOT))
        .query()
        .listOfRows();
  }

  /**
   * Takes a guest's address off their codes, which nobody can use any more.
   *
   * @param email their address, in any case
   * @param instead what stands for it
   */
  public void forget(String email, String instead) {
    jdbc.sql(
            """
            update coupons set guest_email = :instead, version = version + 1
             where tenant_id = :tenantId and guest_email = :email
            """)
        .param("email", email.toLowerCase(Locale.ROOT))
        .param("instead", instead)
        .update();
  }
}
