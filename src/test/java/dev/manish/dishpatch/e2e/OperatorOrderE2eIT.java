package dev.manish.dishpatch.e2e;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/**
 * Operators look at a restaurant's orders and, by their role, refund and cancel them from inside it
 * (KAN-350), over real HTTP with Stripe's API stubbed. Money goes back only with a reason, the
 * refund and the order's history name the operator, and the owner reads all of it in their log.
 */
class OperatorOrderE2eIT extends ApiE2eTest {

  private static final String REASON = "Le client s'est plaint: café froid";

  @Autowired private WireMockServer stripeApi;
  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private StripeStub.Orders stripeOrders;
  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;

  @AfterEach
  void resetStripe() {
    stripeApi.resetAll();
  }

  @Test
  void support_readsOrders_andTheOwnerSeesWhichOneTheyOpened() {
    Tenant tenant = newTenant();
    UUID order = paidOrder(tenant);
    ApiSession support = inside(tenant, OperatorRole.SUPPORT);

    support
        .get("/api/v1/orders")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.orders.length()")
        .isEqualTo(1);
    support.get(path(order)).expectStatus().isOk();
    support.get("%s/refunds".formatted(path(order))).expectStatus().isOk();
    refund(support, order, REASON).expectStatus().isForbidden();
    move(support, order, "CANCELLED", REASON).expectStatus().isForbidden();

    // Opening the one order is logged; the list and the refunds are not.
    owner(tenant)
        .get("/api/v1/audit-events?action=OPERATOR_ACCESS_VIEWED")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(1)
        .jsonPath("$.content[0].targetId")
        .isEqualTo("GET %s".formatted(path(order)));
  }

  @Test
  void billing_refundsWithReason_underTheirOwnName() {
    Tenant tenant = newTenant();
    UUID order = paidOrder(tenant);
    stubRefund();
    ApiSession billing = inside(tenant, OperatorRole.BILLING);

    billing
        .post("%s/refunds/quote".formatted(path(order)), Map.of("kind", "FULL"))
        .expectStatus()
        .isOk();
    refund(billing, order, null)
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("OPERATOR_REASON_REQUIRED");
    refund(billing, order, REASON)
        .expectStatus()
        .isAccepted()
        .expectBody()
        .jsonPath("$.requestedBy")
        .doesNotExist()
        .jsonPath("$.requestedByOperator")
        .isNotEmpty();
    awaitRefundSent();

    owner(tenant)
        .get("/api/v1/audit-events?action=OPERATOR_ACCESS_CHANGED")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(1)
        .jsonPath("$.content[0].outcome")
        .isEqualTo("SUCCESS")
        .jsonPath("$.content[0].operatorName")
        .isNotEmpty()
        .jsonPath("$.content[0].targetId")
        .isEqualTo("POST %s/refunds".formatted(path(order)))
        .jsonPath("$.content[0].note")
        .isEqualTo(REASON);
  }

  @Test
  void billing_onlyCancels_andThePaymentGoesBackInTheirName() {
    Tenant tenant = newTenant();
    UUID order = paidOrder(tenant);
    stubRefund();
    ApiSession billing = inside(tenant, OperatorRole.BILLING);

    move(billing, order, "CONFIRMED", REASON).expectStatus().isForbidden();
    move(billing, order, "CANCELLED", null).expectStatus().isBadRequest();
    move(billing, order, "CANCELLED", REASON)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("CANCELLED")
        .jsonPath("$.history[-1].changedByOperator")
        .isNotEmpty();

    awaitRefundSent();
    owner(tenant)
        .get("%s/refunds".formatted(path(order)))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.refunds[0].requestedByOperator")
        .isNotEmpty();
  }

  @Test
  void administrator_movesAnOrderOn() {
    Tenant tenant = newTenant();
    UUID order = paidOrder(tenant);

    move(inside(tenant, OperatorRole.ADMIN), order, "CONFIRMED", REASON)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("CONFIRMED");
  }

  @Test
  void support_sendsTheReceiptAgain_toTheOrdersOwnAddress() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    String address = newEmail();
    UUID customer = saveUser(tenant, address, Role.CUSTOMER).getId();
    String number = "RE-%s".formatted(TestData.hex(8));
    UUID order =
        stripeOrders.save(
            tenant, cola -> OrderFixtures.customerDelivery(location, customer, cola, number));

    inside(tenant, OperatorRole.SUPPORT)
        .post("%s/receipt-emails".formatted(path(order)), null)
        .expectStatus()
        .isAccepted();

    mailbox().await("Your order %s is placed".formatted(number), address);
  }

  @Test
  void support_findsAnOrder_countsStatuses_andSeesWhereTheMoneyWent() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    String address = newEmail();
    UUID customer = saveUser(tenant, address, Role.CUSTOMER).getId();
    UUID paid =
        stripeOrders.save(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "FS-1"));
    stripeOrders.paid(tenant, paid, "pi_%s".formatted(TestData.hex(24)));
    UUID another = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    stripeOrders.save(
        tenant, cola -> OrderFixtures.customerDelivery(location, another, cola, "FS-2"));
    ApiSession support = inside(tenant, OperatorRole.SUPPORT);

    // By the number, and by the whole email of a signed-in customer.
    for (String typed : List.of("fs-1", address)) {
      support
          .get("/api/v1/orders?search=%s".formatted(typed))
          .expectStatus()
          .isOk()
          .expectBody()
          .jsonPath("$.orders.length()")
          .isEqualTo(1)
          .jsonPath("$.orders[0].orderNumber")
          .isEqualTo("FS-1");
    }
    support
        .get("/api/v1/orders/status-counts?search=fs-")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.total")
        .isEqualTo(2)
        .jsonPath("$.statuses.length()")
        .isEqualTo(OrderStatus.values().length);
    support
        .get("/api/v1/orders/status-counts?orderNumber=FS-2")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.total")
        .isEqualTo(1);
    support
        .get("%s/fee-split".formatted(path(paid)))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.currency")
        .isEqualTo("USD")
        .jsonPath("$.restaurantReceives")
        .isNotEmpty();
    inside(newTenant(), OperatorRole.SUPPORT)
        .get("%s/fee-split".formatted(path(paid)))
        .expectStatus()
        .isNotFound();
  }

  /** Another operator's visit, signed in and inside the restaurant. */
  private ApiSession inside(Tenant tenant, OperatorRole role) {
    String email = newEmail();
    operators.saveAndFlush(
        new Operator(email, passwordEncoder.encode(PASSWORD), TestData.fullName(), role));
    ApiSession operator = browser(tenant);
    operator.signInAsOperator(email, PASSWORD);
    operator
        .post(
            "/api/v1/platform/tenants/%s/operator-access".formatted(tenant.getId()),
            Map.of("reason", "A guest called"))
        .expectStatus()
        .isOk();
    return operator;
  }

  private ApiSession owner(Tenant tenant) {
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(email, PASSWORD);
    return owner;
  }

  private UUID paidOrder(Tenant tenant) {
    UUID location = stripeAccounts.saveLocation(tenant);
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    UUID order =
        stripeOrders.save(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "MS-1"));
    stripeOrders.paid(tenant, order, "pi_%s".formatted(TestData.hex(24)));
    return order;
  }

  /** Without the wait, the refund's job would reach Stripe while another test counts its calls. */
  private void awaitRefundSent() {
    await()
        .atMost(Duration.ofSeconds(60))
        .untilAsserted(() -> stripeApi.verify(1, postRequestedFor(urlPathEqualTo("/v1/refunds"))));
  }

  private void stubRefund() {
    stripeApi.stubFor(
        post(urlPathEqualTo("/v1/refunds"))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withBody(
                        """
                        {"id":"re_%s","object":"refund","amount":250,"status":"pending"}\
                        """
                            .formatted(TestData.hex(24)))));
  }

  private static ResponseSpec refund(ApiSession session, UUID order, String reason) {
    return session.send(
        HttpMethod.POST,
        "%s/refunds".formatted(path(order)),
        Map.of("kind", "FULL", "reason", "Cold food"),
        headers -> {
          headers.set("Idempotency-Key", "key-1");
          say(headers, reason);
        });
  }

  private static ResponseSpec move(ApiSession session, UUID order, String status, String reason) {
    return session.send(
        HttpMethod.PATCH,
        "%s/status".formatted(path(order)),
        Map.of("status", status),
        headers -> {
          headers.set(HttpHeaders.IF_MATCH, "*");
          say(headers, reason);
        });
  }

  /** The operator's reason, encoded as a browser's {@code encodeURIComponent} does. */
  private static void say(HttpHeaders headers, String reason) {
    if (reason != null) {
      headers.set(
          "X-Operator-Reason",
          URLEncoder.encode(reason, StandardCharsets.UTF_8).replace("+", "%20"));
    }
  }

  private static String path(UUID order) {
    return "/api/v1/orders/%s".formatted(order);
  }
}
