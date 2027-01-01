package dev.manish.dishpatch.support;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Turns paid extras on for tests that are not about them (KAN-412). */
// skipcq: JAVA-W1088 A test-data helper, not a test class; the Test prefix names what it holds.
public final class TestExtras {

  private TestExtras() {}

  /**
   * Gives a location the till and the kitchen screen, so that devices can be paired there.
   *
   * @param jdbc the database
   * @param locationId the location
   */
  public static void turnOn(JdbcClient jdbc, UUID locationId) {
    jdbc.sql(
            """
            insert into extra_subscriptions
                (id, tenant_id, extra, location_id, status, currency, monthly_price, setup_fee)
            select uuidv7(), tenant_id, extra, id, 'ACTIVE', 'USD', 0, 0
              from locations cross join (values ('TILL'), ('KITCHEN_SCREEN')) as both_extras (extra)
             where id = :id
            """)
        .param("id", locationId)
        .update();
  }
}
