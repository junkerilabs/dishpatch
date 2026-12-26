package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.notContaining;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuCategoryRepository;
import dev.manish.dishpatch.menu.infrastructure.MenuItemRepository;
import dev.manish.dishpatch.menu.infrastructure.ModifierGroupRepository;
import dev.manish.dishpatch.order.OrderMenu;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.idempotency.IdempotentRequest;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.support.Mailbox;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A location on a monthly plan that turns the Dishpatch fee off (KAN-233): its customers pay no
 * service fee and Stripe is asked for no application fee while the plan is paid for. After a
 * cancelled plan's last day the fee is back, orders placed before keep what they were placed with,
 * and the owner is told of both once.
 */
class FeeWaiverE2eIT extends ApiE2eTest {

  private static final Duration WAIT = Duration.ofSeconds(30);

  @Autowired private AccessTokenIssuer tokens;
  @Autowired private LocationRepository locations;
  @Autowired private MenuCategoryRepository categories;
  @Autowired private MenuItemRepository items;
  @Autowired private ModifierGroupRepository groups;
  @Autowired private TransactionTemplate transactions;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private WireMockServer stripeApi;
  @Autowired private DataSource dataSource;

  private Tenant tenant;
  private UUID location;
  private OrderMenu menu;
  private String owner;
  private JdbcClient jdbc;

  @BeforeEach
  void openLocationWithMenu() {
    jdbc = JdbcClient.create(dataSource);
    tenant = newTenant();
    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              location = locations.save(CheckoutE2eIT.openLocation("main-street")).getId();
              menu = OrderMenu.save(categories, items, groups);
              return null;
            }));
    stripeAccounts.connect(tenant, location, true);
    owner = newEmail();
    saveUser(tenant, owner, Role.OWNER);
  }

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @Test
  void aWaivingPlan_takesTheFeeOff_untilItsPaidPeriodEnds() {
    assertThat(quotedServiceFee()).isEqualTo("1.00");
    String plan = waivingPlan();

    bill(plan, "ACTIVE", Instant.now().plus(Duration.ofDays(30)));

    assertThat(quotedServiceFee()).isEqualTo("0.00");
    JsonNode order = place();
    String orderId = order.get("id").asString();
    assertThat(order.get("totals").get("total").asString()).isEqualTo("26.62");
    assertThat(snapshot(orderId)).isEqualTo("0.00 WAIVED %s".formatted(plan));
    pay(order.get("guestToken").asString());
    stripeApi.verify(
        1,
        postRequestedFor(urlPathEqualTo("/v1/payment_intents"))
            .withRequestBody(containing("amount=2662"))
            .withRequestBody(notContaining("application_fee_amount")));

    bill(plan, "CANCELED", Instant.now().plusSeconds(5));

    String cancelled = "The monthly plan for Main Street was cancelled";
    assertThat(Mailbox.text(mailbox().await(cancelled, owner))).contains("no service fee");
    String ended = "The monthly plan for Main Street has ended";
    assertThat(Mailbox.text(mailbox().await(ended, owner))).contains("service fee");
    await().atMost(WAIT).untilAsserted(() -> assertThat(quotedServiceFee()).isEqualTo("1.00"));
    assertThat(snapshot(orderId)).isEqualTo("0.00 WAIVED %s".formatted(plan));
    assertThat(
            jdbc.sql(
                    """
                    select count(*) from audit_events
                     where tenant_id = :tenantId and action = 'LOCATION_FEE_WAIVER_ENDED'
                    """)
                .param("tenantId", tenant.getId())
                .query(Integer.class)
                .single())
        .isEqualTo(1);
    // The end is handled: no task is left that could tell the owner again.
    await()
        .atMost(WAIT)
        .untilAsserted(
            () ->
                assertThat(
                        jdbc.sql(
                                """
                                select count(*) from scheduled_tasks
                                 where task_name = 'notification-fee-waiver'
                                   and task_instance like :instance
                                """)
                            .param("instance", "%s:%%".formatted(location))
                            .query(Integer.class)
                            .single())
                    .isZero());
    assertThat(mailbox().count(cancelled, owner)).isEqualTo(1);
    assertThat(mailbox().count(ended, owner)).isEqualTo(1);
  }

  private String waivingPlan() {
    return operator()
        .post(
            "/api/v1/platform/plans",
            Map.of(
                "code", "no-fee-%s".formatted(UUID.randomUUID().toString().substring(0, 6)),
                "terms",
                    Map.of("name", "No fees", "price", "99.00", "currency", "USD", "trialDays", 0),
                "waivesDishpatchFee", true))
        .expectStatus()
        .isCreated()
        .expectBody(Map.class)
        .returnResult()
        .getResponseBody()
        .get("id")
        .toString();
  }

  private void bill(String plan, String status, Instant paidThrough) {
    operator()
        .send(
            HttpMethod.PUT,
            "/api/v1/platform/tenants/%s/locations/%s/billing".formatted(tenant.getId(), location),
            Map.of("planId", plan, "status", status, "paidThrough", paidThrough.toString()),
            headers -> {})
        .expectStatus()
        .isOk();
  }

  private ApiSession operator() {
    ApiSession operator = browser(tenant);
    operator.get("/api/v1/auth/csrf").expectStatus().isNoContent();
    operator.useAccessToken(
        tokens.issueForOperator(UUID.randomUUID(), List.of("OPERATOR", "OPERATOR_ADMIN")).value());
    return operator;
  }

  private String quotedServiceFee() {
    return json(
            browser(tenant)
                .post("/api/v1/locations/%s/order-quotes".formatted(location), order())
                .expectStatus()
                .isOk()
                .expectBody()
                .returnResult()
                .getResponseBody())
        .get("serviceFee")
        .asString();
  }

  private JsonNode place() {
    return json(
        browser(tenant)
            .send(
                HttpMethod.POST,
                "/api/v1/locations/%s/orders".formatted(location),
                order(),
                headers -> headers.set(IdempotentRequest.HEADER, "waived-1"))
            .expectStatus()
            .isCreated()
            .expectBody()
            .returnResult()
            .getResponseBody());
  }

  private Map<String, Object> order() {
    return Map.of(
        "fulfillment", "PICKUP",
        "paymentMethod", "ONLINE",
        "tip", "2.40",
        "lines",
            List.of(
                Map.of("itemId", menu.burgerId(), "quantity", 2),
                Map.of("itemId", menu.colaId(), "quantity", 1)),
        "guest",
            Map.of(
                "name", TestData.fullName(), "email", TestData.email(), "phone", "+12125550123"));
  }

  private void pay(String guestToken) {
    stripeApi.stubFor(
        post(urlPathEqualTo("/v1/payment_intents"))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"id":"pi_waived","object":"payment_intent","amount":2662,\
                        "currency":"usd","status":"requires_payment_method",\
                        "client_secret":"pi_waived_secret_e2e"}\
                        """)));
    browser(tenant)
        .post("/api/v1/orders/lookup/%s/payment".formatted(guestToken), Map.of())
        .expectStatus()
        .isOk();
  }

  private String snapshot(String orderId) {
    return jdbc.sql(
            """
            select dishpatch_fee, no_dishpatch_fee_reason, plan_id from orders where id = :id
            """)
        .param("id", UUID.fromString(orderId))
        .query((row, number) ->
            "%s %s %s".formatted(row.getBigDecimal(1), row.getString(2), row.getString(3)))
        .single();
  }

  private static JsonNode json(byte[] body) {
    return JsonMapper.shared().readTree(body);
  }
}
