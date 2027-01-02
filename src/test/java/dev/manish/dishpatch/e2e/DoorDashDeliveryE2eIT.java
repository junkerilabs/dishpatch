package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.jsonResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/**
 * A paid delivery order goes out with a DoorDash driver (KAN-150) and DoorDash's webhooks move it
 * along (KAN-151), over real HTTP with DoorDash stubbed: it is booked once even when the answer is
 * lost, a cancelled order's delivery is cancelled however often it takes, and only webhooks with
 * the location's own value count.
 */
class DoorDashDeliveryE2eIT extends ApiE2eTest {

  /** Longer than the 30 seconds a failed task waits before its first retry. */
  private static final Duration WAIT = Duration.ofSeconds(90);

  private static final String DELIVERIES = "/drive/v2/deliveries";
  private static final String ONE_DELIVERY = DELIVERIES + "/[0-9a-f-]{36}";

  @Autowired private WireMockServer stripeApi;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private StripeStub.Orders stripeOrders;
  @Autowired private DataSource dataSource;

  @AfterEach
  void resetStubs() {
    DoorDashStub.SERVER.resetAll();
    stripeApi.resetAll();
  }

  @Test
  void acceptedOrder_isBookedOnce_andWebhooksMoveItToDelivered() {
    Tenant tenant = newTenant();
    ApiSession owner = signedIn(tenant, Role.OWNER);
    UUID location = connected(tenant, owner);
    String customerEmail = newEmail();
    UUID customer = saveUser(tenant, customerEmail, Role.CUSTOMER).getId();
    UUID order = paidDelivery(tenant, location, customer);
    books("created");

    move(owner, order, "CONFIRMED", 1).expectStatus().isOk();
    awaitDelivery(order, "WAITING_FOR_DRIVER");
    move(owner, order, "PREPARING", 2).expectStatus().isOk();
    ApiSession doorDash = browser(newTenant());
    String delivery = deliveryOf(order);
    Instant pickedUp = Instant.now();
    reports("picked_up");
    webhook(doorDash, location, delivery, "DASHER_PICKED_UP", pickedUp).expectStatus().isOk();
    awaitDelivery(order, "PICKED_UP");
    // DoorDash repeats a webhook, and sends an older one late: neither changes anything.
    webhook(doorDash, location, delivery, "DASHER_PICKED_UP", pickedUp).expectStatus().isOk();
    webhook(doorDash, location, delivery, "DASHER_CONFIRMED", pickedUp.minusSeconds(600))
        .expectStatus()
        .isOk();
    assertThat(count("select count(*) from delivery_events where delivery_id = ?", delivery))
        .isEqualTo(2);

    ApiSession buyer = browser(tenant);
    buyer.signIn(customerEmail, PASSWORD);
    buyer
        .get("/api/v1/orders/%s".formatted(order))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("OUT_FOR_DELIVERY")
        .jsonPath("$.delivery.status")
        .isEqualTo("PICKED_UP")
        .jsonPath("$.delivery.trackingUrl")
        .isEqualTo("https://track.example/1")
        .jsonPath("$.delivery.supportReference")
        .doesNotExist()
        .jsonPath("$.delivery.problem")
        .doesNotExist()
        .jsonPath("$.delivery.fee")
        .doesNotExist()
        .jsonPath("$.delivery.tip")
        .doesNotExist();
    owner
        .get("/api/v1/orders/%s".formatted(order))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.delivery.problem")
        .value(String.class, told -> assertThat(told).contains("DoorDash charges 9.75 USD"));

    reports("delivered");
    webhook(doorDash, location, delivery, "DASHER_DROPPED_OFF", Instant.now())
        .expectStatus()
        .isOk();
    awaitDelivery(order, "DELIVERED");
    owner
        .get("/api/v1/orders/%s".formatted(order))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("DELIVERED")
        .jsonPath("$.delivery.supportReference")
        .isEqualTo("1343593362")
        .jsonPath("$.delivery.fee")
        .isEqualTo("9.75")
        .jsonPath("$.delivery.tip")
        .isEqualTo("3.00")
        .jsonPath("$.delivery.problem")
        .doesNotExist();
    DoorDashStub.SERVER.verify(1, postRequestedFor(urlPathEqualTo(DELIVERIES)));
  }

  @Test
  void partlyRefundedOrder_sendsTheDriverNoMoreTipThanIsLeft() {
    Tenant tenant = newTenant();
    ApiSession owner = signedIn(tenant, Role.OWNER);
    UUID location = connected(tenant, owner);
    UUID order = paidDelivery(tenant, location, customer(tenant));
    JdbcClient.create(dataSource)
        .sql(
            """
            update orders
               set tip = 3, total = total + 3, refunded_amount = total + 1,
                   payment_status = 'PARTIALLY_REFUNDED'
             where id = ?
            """)
        .param(order)
        .update();
    books("created");

    move(owner, order, "CONFIRMED", 1).expectStatus().isOk();

    awaitDelivery(order, "WAITING_FOR_DRIVER");
    DoorDashStub.SERVER.verify(
        1,
        postRequestedFor(urlPathEqualTo(DELIVERIES))
            .withRequestBody(matchingJsonPath("$.tip", equalTo("200"))));
  }

  @Test
  void lostAnswer_isLookedUpOnTheRetry_soNoSecondDriverComes() {
    Tenant tenant = newTenant();
    ApiSession owner = signedIn(tenant, Role.OWNER);
    UUID location = connected(tenant, owner);
    UUID order = paidDelivery(tenant, location, customer(tenant));
    // DoorDash booked it, but its answer never arrived.
    DoorDashStub.SERVER.stubFor(
        post(urlPathEqualTo(DELIVERIES)).willReturn(jsonResponse("{\"code\":\"stub\"}", 503)));
    reports("confirmed");

    move(owner, order, "CONFIRMED", 1).expectStatus().isOk();

    awaitDelivery(order, "DRIVER_ASSIGNED");
    DoorDashStub.SERVER.verify(1, postRequestedFor(urlPathEqualTo(DELIVERIES)));
  }

  @Test
  void cancelledOrder_keepsAskingDoorDashUntilTheDeliveryIsCancelled() {
    Tenant tenant = newTenant();
    ApiSession owner = signedIn(tenant, Role.OWNER);
    UUID location = connected(tenant, owner);
    UUID order = paidDelivery(tenant, location, customer(tenant));
    books("created");
    move(owner, order, "CONFIRMED", 1).expectStatus().isOk();
    awaitDelivery(order, "WAITING_FOR_DRIVER");

    DoorDashStub.SERVER.stubFor(
        put(urlPathMatching(ONE_DELIVERY + "/cancel"))
            .inScenario("cancel")
            .whenScenarioStateIs(Scenario.STARTED)
            .willReturn(jsonResponse("{\"code\":\"stub\"}", 503))
            .willSetStateTo("back"));
    DoorDashStub.SERVER.stubFor(
        put(urlPathMatching(ONE_DELIVERY + "/cancel"))
            .inScenario("cancel")
            .whenScenarioStateIs("back")
            .willReturn(jsonResponse(delivery("cancelled"), 200)));
    stripeApi.stubFor(
        post(urlPathEqualTo("/v1/refunds"))
            .willReturn(
                jsonResponse(
                    """
                    {"id":"re_%s","object":"refund","amount":250,"status":"succeeded"}\
                    """
                        .formatted(TestData.hex(24)),
                    200)));
    move(owner, order, "CANCELLED", 2).expectStatus().isOk();

    awaitDelivery(order, "CANCELLED");
    DoorDashStub.SERVER.verify(2, putRequestedFor(urlPathMatching(ONE_DELIVERY + "/cancel")));
    owner
        .get("/api/v1/orders/%s".formatted(order))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.delivery.status")
        .isEqualTo("CANCELLED")
        .jsonPath("$.delivery.problem")
        .doesNotExist();
    // The refund is done too, so it isn't tried again while another test counts Stripe's calls.
    await()
        .atMost(WAIT)
        .untilAsserted(() ->
            assertThat(
                    JdbcClient.create(dataSource)
                        .sql("select payment_status from orders where id = ?")
                        .param(order)
                        .query(String.class)
                        .single())
                .isEqualTo("REFUNDED"));
  }

  @Test
  void webhooks_countOnlyWithTheLocationsOwnValue() {
    Tenant tenant = newTenant();
    ApiSession owner = signedIn(tenant, Role.OWNER);
    UUID location = connected(tenant, owner);
    ApiSession doorDash = browser(newTenant());
    String unknown = UUID.randomUUID().toString();

    webhook(doorDash, location, unknown, "DASHER_CONFIRMED", Instant.now()).expectStatus().isOk();
    refused(send(doorDash, location, TestData.secret("Basic ", 40), event(unknown)));
    refused(send(doorDash, location, null, event(unknown)));
    UUID unconnected = stripeAccounts.saveLocation(tenant);
    refused(send(doorDash, unconnected, DoorDashStub.WEBHOOK_AUTHORIZATION, event(unknown)));
    refused(send(doorDash, UUID.randomUUID(), DoorDashStub.WEBHOOK_AUTHORIZATION, event(unknown)));
  }

  @Test
  void locationWithDoorDashOff_deliversAsItAlwaysHas() {
    Tenant tenant = newTenant();
    ApiSession owner = signedIn(tenant, Role.OWNER);
    UUID location = stripeAccounts.saveLocation(tenant);
    UUID order = paidDelivery(tenant, location, customer(tenant));

    move(owner, order, "CONFIRMED", 1)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.delivery")
        .doesNotExist();

    assertThat(
            JdbcClient.create(dataSource)
                .sql(
                    """
                    select count(*) from scheduled_tasks
                     where task_name = 'delivery-dispatch' and task_instance = ?
                    """)
                .param(order.toString())
                .query(Integer.class)
                .single())
        .isZero();
  }

  private void books(String status) {
    DoorDashStub.SERVER.stubFor(
        post(urlPathEqualTo(DELIVERIES)).willReturn(jsonResponse(delivery(status), 200)));
  }

  private void reports(String status) {
    DoorDashStub.SERVER.stubFor(
        get(urlPathMatching(ONE_DELIVERY)).willReturn(jsonResponse(delivery(status), 200)));
  }

  private static String delivery(String status) {
    String json =
        """
        {"delivery_status": "%s", "fee": 975, "tip": 300, "support_reference": "1343593362",
         "tracking_url": "https://track.example/1"}
        """;
    return json.formatted(status);
  }

  private static ResponseSpec webhook(
      ApiSession session, UUID location, String delivery, String name, Instant createdAt) {
    return send(
        session,
        location,
        DoorDashStub.WEBHOOK_AUTHORIZATION,
        """
        {"created_at": "%s", "event_name": "%s", "external_delivery_id": "%s"}
        """
            .formatted(createdAt, name, delivery));
  }

  private static String event(String delivery) {
    String json =
        """
        {"created_at": "%s", "event_name": "DASHER_CONFIRMED", "external_delivery_id": "%s"}
        """;
    return json.formatted(Instant.now(), delivery);
  }

  private static ResponseSpec send(
      ApiSession session, UUID location, String authorization, String body) {
    return session.send(
        HttpMethod.POST,
        "/webhooks/doordash/%s".formatted(location),
        body.getBytes(StandardCharsets.UTF_8),
        headers -> {
          headers.setContentType(MediaType.APPLICATION_JSON);
          if (authorization != null) {
            headers.set(HttpHeaders.AUTHORIZATION, authorization);
          }
        });
  }

  private static void refused(ResponseSpec response) {
    response
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("DELIVERY_WEBHOOK_REFUSED");
  }

  private static ResponseSpec move(ApiSession staff, UUID order, String status, long version) {
    return staff.send(
        HttpMethod.PATCH,
        "/api/v1/orders/%s/status".formatted(order),
        Map.of("status", status),
        headers -> headers.set(HttpHeaders.IF_MATCH, "\"%d\"".formatted(version)));
  }

  private void awaitDelivery(UUID order, String status) {
    await()
        .atMost(WAIT)
        .untilAsserted(() ->
            assertThat(
                    JdbcClient.create(dataSource)
                        .sql("select status from deliveries where order_id = ?")
                        .param(order)
                        .query(String.class)
                        .optional())
                .contains(status));
  }

  private String deliveryOf(UUID order) {
    return JdbcClient.create(dataSource)
        .sql("select id from deliveries where order_id = ?")
        .param(order)
        .query(UUID.class)
        .single()
        .toString();
  }

  private int count(String sql, String delivery) {
    return JdbcClient.create(dataSource)
        .sql(sql)
        .param(UUID.fromString(delivery))
        .query(Integer.class)
        .single();
  }

  /** A location that takes cards and has turned its DoorDash account on. */
  private UUID connected(Tenant tenant, ApiSession owner) {
    UUID location = stripeAccounts.saveLocation(tenant);
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/admin/locations/%s/integrations/DOORDASH".formatted(location),
            Map.of(
                "settings", DoorDashStub.SETTINGS,
                "secrets", DoorDashStub.SECRETS,
                "enabled", true),
            headers -> headers.set(HttpHeaders.IF_MATCH, "\"0\""))
        .expectStatus()
        .isOk();
    return location;
  }

  private UUID paidDelivery(Tenant tenant, UUID location, UUID customer) {
    UUID order =
        stripeOrders.save(
            tenant,
            cola ->
                OrderFixtures.paidOnline(
                    OrderFixtures.customerDelivery(location, customer, cola, "MS-1")));
    stripeOrders.paid(tenant, order, "pi_%s".formatted(TestData.hex(24)));
    return order;
  }

  private UUID customer(Tenant tenant) {
    return saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
  }

  private ApiSession signedIn(Tenant tenant, Role role) {
    String email = newEmail();
    saveUser(tenant, email, role);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }
}
