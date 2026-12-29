package dev.manish.dishpatch.e2e;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.platform.domain.Tenant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;

/**
 * Staff move an order through its statuses over real HTTP (KAN-296): accepting and starting it with
 * the version they read, a stale version or a move the state machine refuses is turned down, an
 * online order whose payment has not arrived cannot be accepted (BR-023), and only staff at the
 * order's location can move it (BR-007).
 */
class OrderStatusE2eIT extends ApiE2eTest {

  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private StripeStub.Orders stripeOrders;

  @Test
  void staff_acceptAndStartAnOrder_withTheVersionTheyRead() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    String customerEmail = newEmail();
    UUID customer = saveUser(tenant, customerEmail, Role.CUSTOMER).getId();
    UUID order =
        stripeOrders.save(
            tenant, cola -> OrderFixtures.customerDelivery(location, customer, cola, number()));

    owner
        .get(path(order).replace("/status", ""))
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"0\"");
    move(owner, order, "CONFIRMED", null)
        .expectStatus()
        .isEqualTo(428)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("PRECONDITION_REQUIRED");
    move(owner, order, "CONFIRMED", "\"0\"")
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"1\"")
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("CONFIRMED")
        .jsonPath("$.history[-1].to")
        .isEqualTo("CONFIRMED");
    // Someone else moved it since this version was read.
    move(owner, order, "PREPARING", "\"0\"").expectStatus().isEqualTo(412);
    move(owner, order, "PREPARING", "\"1\"")
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"2\"")
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("PREPARING");
    move(owner, order, "CONFIRMED", "\"2\"")
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("ORDER_STATUS_NOT_ALLOWED");

    // Staff see which of them made a change; the customer sees the change alone.
    ApiSession customerSession = browser(tenant);
    customerSession.signIn(customerEmail, PASSWORD);
    String detail = path(order).replace("/status", "");
    owner
        .get(detail)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.history[-1].changedBy")
        .isNotEmpty();
    customerSession
        .get(detail)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.history[-1].to")
        .isEqualTo("PREPARING")
        .jsonPath("$..changedBy")
        .isEmpty();
  }

  @Test
  void onlineOrdersAwaitingPayment_cannotBeAccepted_andOnlyStaffThereMoveOrders() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    String customerEmail = newEmail();
    UUID customer = saveUser(tenant, customerEmail, Role.CUSTOMER).getId();
    UUID unpaid =
        stripeOrders.save(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, number()));

    move(owner, unpaid, "CONFIRMED", "\"0\"")
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("ORDER_NOT_PAID");

    ApiSession customerSession = browser(tenant);
    customerSession.signIn(customerEmail, PASSWORD);
    move(customerSession, unpaid, "CANCELLED", "\"0\"").expectStatus().isForbidden();

    // A manager assigned to another location cannot tell the order exists.
    UUID elsewhere = stripeAccounts.saveLocation(tenant);
    String managerEmail = newEmail();
    UUID managerId = saveUser(tenant, managerEmail, Role.MANAGER).getId();
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/locations/%s/staff/%s".formatted(elsewhere, managerId),
            null,
            headers -> {})
        .expectStatus()
        .is2xxSuccessful();
    ApiSession manager = browser(tenant);
    manager.signIn(managerEmail, PASSWORD);
    move(manager, unpaid, "CANCELLED", "\"0\"").expectStatus().isNotFound();

    // Cancelling is the one move an unpaid online order allows (BR-023).
    move(owner, unpaid, "CANCELLED", "\"0\"")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("CANCELLED");
  }

  @Test
  void orderToEatIn_goesFromReadyToServed_andIsPaidThen() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    UUID order =
        stripeOrders.save(
            tenant,
            cola ->
                OrderFixtures.forHere(
                    OrderFixtures.customerPickupPaidOnline(location, customer, cola, number()),
                    "Table 12"));

    move(owner, order, "READY_FOR_PICKUP", "\"0\"").expectStatus().isEqualTo(422);
    move(owner, order, "READY", "\"0\"")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.fulfillment")
        .isEqualTo("FOR_HERE")
        .jsonPath("$.label")
        .isEqualTo("Table 12")
        .jsonPath("$.payment")
        .isEqualTo("CASH_DUE");
    move(owner, order, "SERVED", "\"1\"")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.status")
        .isEqualTo("SERVED")
        .jsonPath("$.payment")
        .isEqualTo("PAID");
    move(owner, order, "CANCELLED", "\"2\"").expectStatus().isEqualTo(422);
  }

  @Test
  void cashOrder_isPaidOnceHandedOver_andStillTakesNoCardRefund() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    String ownerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    String customerEmail = newEmail();
    UUID customer = saveUser(tenant, customerEmail, Role.CUSTOMER).getId();
    UUID order =
        stripeOrders.save(
            tenant, cola -> OrderFixtures.customerDelivery(location, customer, cola, number()));

    move(owner, order, "OUT_FOR_DELIVERY", "\"0\"").expectStatus().isOk();
    owner
        .get(detail(order))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.payment")
        .isEqualTo("CASH_DUE");
    move(owner, order, "DELIVERED", "\"1\"")
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, "\"2\"");

    owner
        .get("/api/v1/orders")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.orders[0].payment")
        .isEqualTo("PAID")
        .jsonPath("$.orders[0].paymentMethod")
        .isEqualTo("CASH_ON_DELIVERY");
    ApiSession customerSession = browser(tenant);
    customerSession.signIn(customerEmail, PASSWORD);
    customerSession
        .get(detail(order))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.payment")
        .isEqualTo("PAID")
        .jsonPath("$.paymentMethod")
        .isEqualTo("CASH_ON_DELIVERY");
    owner
        .post("%s/refunds/quote".formatted(detail(order)), Map.of("kind", "FULL"))
        .expectStatus()
        .is4xxClientError()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("REFUND_NOT_REFUNDABLE");
  }

  private static ResponseSpec move(ApiSession session, UUID order, String status, String etag) {
    return session.send(
        HttpMethod.PATCH,
        path(order),
        Map.of("status", status, "reason", "Kitchen update"),
        headers -> {
          if (etag != null) {
            headers.set(HttpHeaders.IF_MATCH, etag);
          }
        });
  }

  private static String path(UUID order) {
    return "%s/status".formatted(detail(order));
  }

  private static String detail(UUID order) {
    return "/api/v1/orders/%s".formatted(order);
  }

  private static String number() {
    return "ST-%s".formatted(UUID.randomUUID().toString().substring(0, 8));
  }
}
