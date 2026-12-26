package dev.manish.dishpatch.support;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Connected Stripe accounts for tests in modules that only need a location to take cards. */
// skipcq: JAVA-W1088 A test-data helper, not a test class; the Test prefix names what it holds.
public final class TestPaymentAccounts {

  private TestPaymentAccounts() {}

  /**
   * Connects a location to an account that Stripe lets take charges.
   *
   * @param jdbc the database
   * @param tenantId the tenant that owns the location
   * @param locationId the location
   */
  public static void connect(JdbcClient jdbc, UUID tenantId, UUID locationId) {
    jdbc.sql(
            """
            insert into payment_accounts (id, tenant_id, location_id, provider, external_id,
                                          charges_enabled)
            values (?, ?, ?, 'STRIPE', ?, true)
            """)
        .params(UUID.randomUUID(), tenantId, locationId, "acct_%s".formatted(TestData.hex(16)))
        .update();
  }
}
