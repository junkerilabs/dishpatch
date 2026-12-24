package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.http.RequestMethod;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * Payouts to a location's bank over real HTTP (KAN-319), with Stripe's API stubbed: the owner sees
 * each payout, why one failed and the orders inside it, nobody else does, and nothing is ever sent
 * to Stripe but reads. Also the refunds across orders that managers see for their locations.
 */
class PayoutE2eIT extends ApiE2eTest {

  @Autowired private WireMockServer stripeApi;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private StripeStub.Orders stripeOrders;
  @Autowired private DataSource dataSource;

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @Test
  void owner_seesPayoutsWithTheirOrders_whyOneFailed_andTheMonth() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    UUID order = paidOrder(tenant, location, "MS-1");
    String charge = "ch_%s".formatted(TestData.hex(24));
    JdbcClient.create(dataSource)
        .sql("update payments set charge_id = :charge where order_id = :order")
        .param("charge", charge)
        .param("order", order)
        .update();
    stub(
        "/v1/payouts",
        """
        {"object":"list","has_more":true,"data":[
         {"id":"po_new","object":"payout","amount":214,"currency":"usd","status":"in_transit",
          "arrival_date":4070908800,"automatic":true,
          "destination":{"id":"ba_1","object":"bank_account","bank_name":"CHASE","last4":"6789",
           "routing_number":"110000000","account_holder_name":"Private"}},
         {"id":"po_old","object":"payout","amount":500,"currency":"usd","status":"failed",
          "arrival_date":1798070400,"automatic":false,"failure_code":"account_closed",
          "failure_message":"private detail"}]}
        """);
    stub(
        "/v1/payouts/po_new",
        """
        {"id":"po_new","object":"payout","amount":214,"currency":"usd","status":"in_transit",
         "arrival_date":4070908800,"automatic":true}
        """);
    stub(
        "/v1/balance_transactions",
        """
        {"object":"list","has_more":false,"data":[
         {"id":"txn_2","object":"balance_transaction","reporting_category":"payout","amount":-214,
          "fee":0,"currency":"usd","created":1797984000,"source":"po_new"},
         {"id":"txn_1","object":"balance_transaction","reporting_category":"charge","amount":250,
          "fee":36,"currency":"usd","created":1797980000,"source":"%s"}]}
        """
            .formatted(charge));
    stub(
        "/v1/balance",
        """
        {"object":"balance","available":[{"amount":0,"currency":"usd"}],
         "pending":[{"amount":120635,"currency":"usd"}]}
        """);
    ApiSession owner = signedIn(tenant, Role.OWNER);

    owner
        .get("%s/payouts?size=2".formatted(path(location)))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.nextCursor")
        .isEqualTo("po_old")
        .jsonPath("$.payouts[0].payout.amount.amount")
        .isEqualTo("2.14")
        .jsonPath("$.payouts[0].payout.bank.name")
        .isEqualTo("CHASE")
        .jsonPath("$.payouts[0].payout.bank.last4")
        .isEqualTo("6789")
        .jsonPath("$.payouts[0].payout.bank.length()")
        .isEqualTo(2)
        .jsonPath("$.payouts[0].parts.payments")
        .isEqualTo(1)
        .jsonPath("$.payouts[0].parts.sales.amount")
        .isEqualTo("2.50")
        .jsonPath("$.payouts[0].parts.fees.amount")
        .isEqualTo("-0.36")
        .jsonPath("$.payouts[1].payout.status")
        .isEqualTo("FAILED")
        .jsonPath("$.payouts[1].payout.failureReason")
        .isEqualTo("The bank account is closed. Add another bank account in your Stripe Dashboard.")
        .jsonPath("$.payouts[1].parts")
        .doesNotExist();
    owner
        .get("%s/payouts/po_new".formatted(path(location)))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.entries.length()")
        .isEqualTo(1)
        .jsonPath("$.entries[0].kind")
        .isEqualTo("SALE")
        .jsonPath("$.entries[0].orderId")
        .isEqualTo(order.toString())
        .jsonPath("$.entries[0].orderNumber")
        .isEqualTo("MS-1");

    String thisMonth =
        """
        {"object":"list","has_more":false,"data":[
         {"id":"po_new","object":"payout","amount":214,"currency":"usd","status":"in_transit",
          "arrival_date":4070908800,"automatic":true},
         {"id":"po_paid","object":"payout","amount":700,"currency":"usd","status":"paid",
          "arrival_date":%d,"automatic":true}]}
        """;
    LocalDate firstDay = LocalDate.now(ZoneId.of("America/New_York")).withDayOfMonth(1);
    stub("/v1/payouts", thisMonth.formatted(firstDay.atStartOfDay(ZoneOffset.UTC).toEpochSecond()));
    owner
        .get("%s/overview".formatted(path(location)))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.nextPayout.id")
        .isEqualTo("po_new")
        .jsonPath("$.processing[0].amount")
        .isEqualTo("1206.35")
        .jsonPath("$.month.payouts")
        .isEqualTo(1)
        .jsonPath("$.month.paidOut.amount")
        .isEqualTo("7.00")
        .jsonPath("$.month.cardSales.amount")
        .isEqualTo("2.50");

    stripeApi.verify(
        getRequestedFor(urlPathEqualTo("/v1/balance"))
            .withHeader("Stripe-Account", equalTo(StripeStub.accountId(location))));
    assertThat(stripeApi.getAllServeEvents())
        .allSatisfy(call -> assertThat(call.getRequest().getMethod()).isEqualTo(RequestMethod.GET));
  }

  @Test
  void managers_andLocationsWithoutStripe_areRefusedClearly() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    UUID unconnected = stripeAccounts.saveUnconnectedLocation(tenant);
    UUID elsewhere = stripeAccounts.saveLocation(newTenant());
    ApiSession owner = signedIn(tenant, Role.OWNER);
    final ApiSession manager = signedIn(tenant, Role.MANAGER);

    for (String page : new String[] {"payouts", "payouts/po_1", "overview"}) {
      manager.get("%s/%s".formatted(path(location), page)).expectStatus().isForbidden();
      refused(owner, "%s/%s".formatted(path(unconnected), page), 422, "PAYMENTS_NOT_CONFIGURED");
      refused(owner, "%s/%s".formatted(path(elsewhere), page), 404, "NOT_FOUND");
    }
    stripeApi.verify(0, getRequestedFor(anyUrl()));

    stripeApi.stubFor(get(anyUrl()).willReturn(json("{\"error\":{}}").withStatus(500)));
    refused(owner, "%s/payouts".formatted(path(location)), 502, "PAYMENT_PROVIDER_FAILED");
    refused(owner, "%s/payouts?size=26".formatted(path(location)), 400, "VALIDATION_FAILED");
  }

  @Test
  void refundsAcrossOrders_arePagedNewestFirst_andManagersSeeOnlyTheirLocations() {
    Tenant tenant = newTenant();
    UUID main = stripeAccounts.saveLocation(tenant);
    UUID harbor = stripeAccounts.saveLocation(tenant);
    final UUID first = refundedOrder(tenant, main, "MS-1", "2026-12-20T10:00:00Z");
    final UUID second = refundedOrder(tenant, harbor, "HB-1", "2026-12-21T10:00:00Z");
    ApiSession owner = signedIn(tenant, Role.OWNER);

    byte[] page =
        owner
            .get("/api/v1/refunds?size=1")
            .expectStatus()
            .isOk()
            .expectBody()
            .jsonPath("$.refunds.length()")
            .isEqualTo(1)
            .jsonPath("$.refunds[0].orderId")
            .isEqualTo(second.toString())
            .jsonPath("$.refunds[0].orderNumber")
            .isEqualTo("HB-1")
            .jsonPath("$.refunds[0].reason")
            .isEqualTo("Order arrived late")
            .jsonPath("$.refunds[0].amount.amount")
            .isEqualTo("1.00")
            .returnResult()
            .getResponseBody();
    String cursor = JsonMapper.shared().readTree(page).get("nextCursor").asString();
    owner
        .get("/api/v1/refunds?size=1&cursor=%s".formatted(cursor))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.refunds[0].orderId")
        .isEqualTo(first.toString())
        .jsonPath("$.nextCursor")
        .doesNotExist();
    refused(owner, "/api/v1/refunds?cursor=nonsense", 400, "VALIDATION_FAILED");

    String email = newEmail();
    UUID managerId = saveUser(tenant, email, Role.MANAGER).getId();
    ApiSession manager = browser(tenant);
    manager.signIn(email, PASSWORD);
    manager
        .get("/api/v1/refunds")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.refunds")
        .isEmpty();
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/locations/%s/staff/%s".formatted(harbor, managerId),
            null,
            headers -> {})
        .expectStatus()
        .is2xxSuccessful();
    manager
        .get("/api/v1/refunds")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.refunds.length()")
        .isEqualTo(1)
        .jsonPath("$.refunds[0].locationId")
        .isEqualTo(harbor.toString());
    refused(manager, "/api/v1/refunds?locationId=%s".formatted(main), 403, "LOCATION_NOT_ASSIGNED");
  }

  private UUID refundedOrder(Tenant tenant, UUID location, String number, String at) {
    UUID order = paidOrder(tenant, location, number);
    JdbcClient.create(dataSource)
        .sql(
            """
            insert into refunds (id, tenant_id, order_id, payment_id, location_id, kind, amount,
                                 currency, status, reason, requested_by, paid_back_in_full,
                                 created_at)
            select gen_random_uuid(), p.tenant_id, p.order_id, p.id, p.location_id, 'AMOUNT', 1.00,
                   p.currency, 'PENDING', 'Order arrived late', o.customer_id, false,
                   cast(:at as timestamptz)
              from payments p join orders o on o.id = p.order_id where p.order_id = :order
            """)
        .param("at", at)
        .param("order", order)
        .update();
    return order;
  }

  private UUID paidOrder(Tenant tenant, UUID location, String number) {
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    UUID order =
        stripeOrders.save(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, number));
    stripeOrders.paid(tenant, order, "pi_%s".formatted(TestData.hex(24)));
    return order;
  }

  private void stub(String path, String body) {
    stripeApi.stubFor(get(urlPathEqualTo(path)).willReturn(json(body)));
  }

  private static ResponseDefinitionBuilder json(String body) {
    return aResponse().withHeader("Content-Type", "application/json").withBody(body);
  }

  private static void refused(ApiSession session, String path, int status, String code) {
    session
        .get(path)
        .expectStatus()
        .isEqualTo(status)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo(code);
  }

  private ApiSession signedIn(Tenant tenant, Role role) {
    String email = newEmail();
    saveUser(tenant, email, role);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private static String path(UUID location) {
    return "/api/v1/admin/locations/%s/payments".formatted(location);
  }
}
