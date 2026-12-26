package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestLocations;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * An operator reads how far Stripe's fees are from the estimate (KAN-235) and which orders carry no
 * Dishpatch fee (KAN-236), across restaurants. The location is in Chicago, six hours behind UTC.
 */
class FeeReportE2eIT extends ApiE2eTest {

  private static final String PROCESSING = "/api/v1/platform/reports/processing-fees";
  private static final String ORDERS = "/api/v1/platform/reports/order-fees";

  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;

  private JdbcClient jdbc;
  private Tenant tenant;
  private UUID location;

  @BeforeEach
  void openLocation() {
    jdbc = JdbcClient.create(dataSource);
    tenant = newTenant();
    location = TestLocations.insert(jdbc, tenant.getId());
  }

  @Test
  void processingFees_areSummedByLocalDay_andOrdersStillWaitingAreCountedApart() {
    // Two on December 4 in Chicago, one of them already December 5 in UTC; one still waits.
    paid("2026-12-04T18:00:00Z", "0.59", "0.70");
    paid("2026-12-05T03:00:00Z", "0.59", "0.55");
    paid("2026-12-04T19:00:00Z", "0.59", null);
    paid("2026-12-05T18:00:00Z", "0.59", "0.59");
    // The day before the range in Chicago, though in it in UTC.
    paid("2026-12-01T03:00:00Z", "0.59", "0.70");

    operator()
        .get("%s?from=2026-12-01&to=2026-12-31&tenantId=%s".formatted(PROCESSING, tenant.getId()))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.page.totalElements")
        .isEqualTo(2)
        .jsonPath("$.content[0].day")
        .isEqualTo("2026-12-05")
        .jsonPath("$.content[0].difference")
        .isEqualTo("0.00")
        .jsonPath("$.content[1].tenantName")
        .isEqualTo(tenant.getName())
        .jsonPath("$.content[1].locationId")
        .isEqualTo(location.toString())
        .jsonPath("$.content[1].locationName")
        .isEqualTo("Downtown")
        .jsonPath("$.content[1].day")
        .isEqualTo("2026-12-04")
        .jsonPath("$.content[1].currency")
        .isEqualTo("USD")
        .jsonPath("$.content[1].orders")
        .isEqualTo(3)
        .jsonPath("$.content[1].waitingOrders")
        .isEqualTo(1)
        .jsonPath("$.content[1].estimatedFee")
        .isEqualTo("1.18")
        .jsonPath("$.content[1].actualFee")
        .isEqualTo("1.25")
        .jsonPath("$.content[1].difference")
        .isEqualTo("0.07");
  }

  @Test
  void orderFees_putEveryCountedOrderInOneGroup_byLocalMonth_archivedLocationsIncluded() {
    order("ONLINE", "PAID", "40.00", "1.00", null, "2026-12-05T18:00:00Z");
    order("ONLINE", "PAID", "20.00", "0.50", null, "2026-12-06T18:00:00Z");
    order("CASH_ON_PICKUP", "PENDING", "15.00", "0", "CASH", "2026-12-06T18:00:00Z");
    order("CASH_ON_DELIVERY", "PAID", "0", "0", "CASH", "2026-12-06T18:00:00Z");
    order("ONLINE", "PAID", "0", "0", "ZERO_TOTAL", "2026-12-06T18:00:00Z");
    order("ONLINE", "PAID", "30.00", "0", "WAIVED", "2026-12-06T18:00:00Z");
    order("ONLINE", "PAID", "12.00", "0", null, "2026-12-06T18:00:00Z");
    // Never paid, so in no group.
    order("ONLINE", "FAILED", "99.00", "1.00", null, "2026-12-06T18:00:00Z");
    // Still November in Chicago.
    order("ONLINE", "PAID", "10.00", "1.00", null, "2026-12-01T03:00:00Z");
    TestLocations.archive(jdbc, location);

    operator()
        .get("%s?from=2026-11&to=2026-12&locationId=%s".formatted(ORDERS, location))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.page.totalElements")
        .isEqualTo(2)
        .jsonPath("$.content[0].month")
        .isEqualTo("2026-12")
        .jsonPath("$.content[0].locationName")
        .isEqualTo("Downtown")
        .jsonPath("$.content[0].cash.orders")
        .isEqualTo(2)
        .jsonPath("$.content[0].cash.total")
        .isEqualTo("15.00")
        .jsonPath("$.content[0].zeroTotal.orders")
        .isEqualTo(1)
        .jsonPath("$.content[0].waived.orders")
        .isEqualTo(1)
        .jsonPath("$.content[0].waived.total")
        .isEqualTo("30.00")
        .jsonPath("$.content[0].cardWithFee.orders")
        .isEqualTo(2)
        .jsonPath("$.content[0].cardWithFee.total")
        .isEqualTo("60.00")
        .jsonPath("$.content[0].cardWithoutFee.total")
        .isEqualTo("12.00")
        .jsonPath("$.content[0].dishpatchFees")
        .isEqualTo("1.50")
        .jsonPath("$.content[1].month")
        .isEqualTo("2026-11")
        .jsonPath("$.content[1].cardWithFee.orders")
        .isEqualTo(1);
  }

  @Test
  void rangeThatEndsBeforeItStarts_isRefused() {
    operator()
        .get("%s?from=2026-12-02&to=2026-12-01".formatted(PROCESSING))
        .expectStatus()
        .isBadRequest();
    operator().get("%s?from=2026-12&to=2026-11".formatted(ORDERS)).expectStatus().isBadRequest();
  }

  @Test
  void ownersAndSignedOutCallers_areRefused() {
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(email, PASSWORD);

    for (String report : List.of(PROCESSING, ORDERS)) {
      owner.get(report).expectStatus().isUnauthorized();
      browser(tenant).get(report).expectStatus().isUnauthorized();
    }
  }

  private ApiSession operator() {
    ApiSession session = browser(tenant);
    session.useAccessToken(tokens.issueForOperator(UUID.randomUUID(), List.of("OPERATOR")).value());
    return session;
  }

  /** A card order and its payment, with what Stripe charged or {@code null} while it waits. */
  private void paid(String at, String estimated, String actual) {
    UUID order = order("ONLINE", "PAID", "10.00", "1.00", null, at);
    BigDecimal fee = actual == null ? null : new BigDecimal(actual);
    jdbc.sql(
            """
            insert into payments (id, tenant_id, order_id, location_id, attempt, provider,
                                  external_id, status, amount, currency, estimated_processing_fee,
                                  balance_transaction_id, actual_processing_fee,
                                  processing_fee_difference, created_at)
            values (:id, :tenant, :order, :location, 1, 'STRIPE', :external, 'SUCCEEDED', 10,
                    'USD', :estimated, :transaction, :actual, :difference, :at)
            """)
        .param("id", UUID.randomUUID())
        .param("tenant", tenant.getId())
        .param("order", order)
        .param("location", location)
        .param("external", "pi_%s".formatted(TestData.hex(24)))
        .param("estimated", new BigDecimal(estimated))
        .param("transaction", fee == null ? null : "txn_%s".formatted(TestData.hex(24)))
        .param("actual", fee)
        .param("difference", fee == null ? null : fee.subtract(new BigDecimal(estimated)))
        .param("at", Instant.parse(at).atOffset(ZoneOffset.UTC))
        .update();
  }

  private UUID order(
      String method, String payment, String total, String fee, String noFeeReason, String at) {
    UUID id = UUID.randomUUID();
    jdbc.sql(
            """
            insert into orders (id, tenant_id, location_id, order_number, guest_name, guest_email,
                                guest_phone, fulfillment, payment_method, payment_status, status,
                                currency, tax_rate, subtotal, tax, total, placed_at, dishpatch_fee,
                                no_dishpatch_fee_reason)
            values (:id, :tenant, :location, :number, :name, :email, '+15555550100', 'PICKUP',
                    :method, :payment, 'PICKED_UP', 'USD', 0, :total, 0, :total, :at, :fee, :reason)
            """)
        .param("id", id)
        .param("tenant", tenant.getId())
        .param("location", location)
        .param("number", TestData.hex(12))
        .param("name", TestData.fullName())
        .param("email", TestData.email())
        .param("method", method)
        .param("payment", payment)
        .param("total", new BigDecimal(total))
        .param("at", Instant.parse(at).atOffset(ZoneOffset.UTC))
        .param("fee", new BigDecimal(fee))
        .param("reason", noFeeReason)
        .update();
    return id;
  }
}
