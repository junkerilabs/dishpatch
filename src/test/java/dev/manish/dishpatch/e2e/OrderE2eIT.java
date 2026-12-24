package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.platform.domain.Tenant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Order lists and details over real HTTP (KAN-97): owners see every location, managers only theirs
 * (BR-007), customers only their own orders, and pages follow one another by cursor without gaps or
 * repeats.
 */
class OrderE2eIT extends ApiE2eTest {

  private static final String PATH = "/api/v1/orders";

  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private StripeStub.Orders stripeOrders;
  @Autowired private DataSource dataSource;

  @Test
  void owners_pageEveryOrderByCursor_andManagersSeeOnlyTheirLocation() {
    Tenant tenant = newTenant();
    UUID main = stripeAccounts.saveLocation(tenant);
    UUID harbor = stripeAccounts.saveLocation(tenant);
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    List<UUID> all = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      all.add(order(tenant, main, customer, "MS-%d".formatted(i)));
    }
    all.add(order(tenant, harbor, customer, "HB-1"));
    ApiSession owner = signedIn(tenant, Role.OWNER);

    List<String> seen = new ArrayList<>();
    String cursor = null;
    do {
      JsonNode page =
          read(
              owner,
              cursor == null
                  ? "%s?size=3".formatted(PATH)
                  : "%s?size=3&cursor=%s".formatted(PATH, cursor));
      page.get("orders").forEach(order -> seen.add(order.get("id").asString()));
      cursor = page.hasNonNull("nextCursor") ? page.get("nextCursor").asString() : null;
    } while (cursor != null);
    assertThat(seen)
        .hasSize(4)
        .doesNotHaveDuplicates()
        .containsExactlyInAnyOrderElementsOf(all.stream().map(UUID::toString).toList());

    String managerEmail = newEmail();
    UUID manager = saveUser(tenant, managerEmail, Role.MANAGER).getId();
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/locations/%s/staff/%s".formatted(harbor, manager),
            null,
            headers -> {})
        .expectStatus()
        .is2xxSuccessful();
    ApiSession boss = browser(tenant);
    boss.signIn(managerEmail, PASSWORD);
    JsonNode harborOnly = read(boss, PATH);
    assertThat(harborOnly.get("orders")).hasSize(1);
    assertThat(harborOnly.get("orders").get(0).get("orderNumber").asString()).isEqualTo("HB-1");
    boss.get("%s?locationId=%s".formatted(PATH, main))
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("LOCATION_NOT_ASSIGNED");
    boss.get("%s/%s".formatted(PATH, all.get(0))).expectStatus().isNotFound();
    boss.get("%s/%s".formatted(PATH, all.get(3)))
        .expectStatus()
        .isOk()
        .expectHeader()
        .exists("ETag")
        .expectBody()
        .jsonPath("$.lines[0].itemName")
        .isEqualTo("Cola")
        .jsonPath("$.payment")
        .isEqualTo("AWAITING_CARD_PAYMENT")
        .jsonPath("$.totals.total")
        .isEqualTo(2.5);
  }

  @Test
  void customers_seeOnlyTheirOwnOrders_andFiltersNarrowTheList() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    String email = newEmail();
    UUID ana = saveUser(tenant, email, Role.CUSTOMER).getId();
    UUID theirs = order(tenant, location, ana, "MS-1");
    final UUID someoneElses =
        order(tenant, location, saveUser(tenant, newEmail(), Role.CUSTOMER).getId(), "MS-2");
    ApiSession customer = browser(tenant);
    customer.signIn(email, PASSWORD);

    JsonNode mine = read(customer, PATH);
    assertThat(mine.get("orders")).hasSize(1);
    assertThat(mine.get("orders").get(0).get("id").asString()).isEqualTo(theirs.toString());
    assertThat(mine.hasNonNull("nextCursor")).isFalse();
    customer.get("%s/%s".formatted(PATH, theirs)).expectStatus().isOk();
    customer.get("%s/%s".formatted(PATH, someoneElses)).expectStatus().isNotFound();

    ApiSession owner = signedIn(tenant, Role.OWNER);
    assertThat(read(owner, "%s?orderNumber=MS-2".formatted(PATH)).get("orders")).hasSize(1);
    assertThat(read(owner, "%s?status=CONFIRMED".formatted(PATH)).get("orders")).isEmpty();
    assertThat(read(owner, "%s?fulfillment=PICKUP".formatted(PATH)).get("orders")).hasSize(2);
    assertThat(read(owner, "%s?fulfillment=DELIVERY".formatted(PATH)).get("orders")).isEmpty();
    assertThat(
            read(owner, "%s?from=2000-01-01T00:00:00Z&to=2001-01-01T00:00:00Z".formatted(PATH))
                .get("orders"))
        .isEmpty();
  }

  @Test
  void kitchen_readsEveryOpenOrderWithItsItems_inOneCall() {
    Tenant tenant = newTenant();
    UUID location = stripeAccounts.saveLocation(tenant);
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    final UUID pending = order(tenant, location, customer, "MS-1");
    final UUID preparing = order(tenant, location, customer, "MS-2");
    final UUID pickedUp = order(tenant, location, customer, "MS-3");
    JdbcClient jdbc = JdbcClient.create(dataSource);
    setStatus(jdbc, preparing, "PREPARING");
    setStatus(jdbc, pickedUp, "PICKED_UP");
    jdbc.sql(
            """
            update order_items set special_instructions = 'No ice' where order_id = :id
            """)
        .param("id", preparing)
        .update();
    jdbc.sql("update orders set special_instructions = 'Ring the bell' where id = :id")
        .param("id", preparing)
        .update();
    ApiSession owner = signedIn(tenant, Role.OWNER);

    JsonNode open =
        read(
                owner,
                "%s?statuses=PENDING&statuses=CONFIRMED&statuses=PREPARING&statuses=READY"
                    .formatted(PATH))
            .get("orders");

    assertThat(ids(open)).containsExactlyInAnyOrder(pending.toString(), preparing.toString());
    JsonNode row =
        open.get(0).get("id").asString().equals(preparing.toString()) ? open.get(0) : open.get(1);
    assertThat(row.get("specialInstructions").asString()).isEqualTo("Ring the bell");
    // The items look the same in the list as on the order itself.
    assertThat(row.get("lines"))
        .isEqualTo(read(owner, "%s/%s".formatted(PATH, preparing)).get("lines"));
    assertThat(row.get("lines").get(0).get("itemName").asString()).isEqualTo("Cola");
    assertThat(row.get("lines").get(0).get("specialInstructions").asString()).isEqualTo("No ice");
    assertThat(ids(read(owner, "%s?status=PICKED_UP".formatted(PATH)).get("orders")))
        .containsExactly(pickedUp.toString());
    assertThat(
            ids(read(owner, "%s?status=PICKED_UP&statuses=PENDING".formatted(PATH)).get("orders")))
        .containsExactlyInAnyOrder(pickedUp.toString(), pending.toString());
  }

  private static void setStatus(JdbcClient jdbc, UUID order, String status) {
    jdbc.sql("update orders set status = :status where id = :id")
        .param("status", status)
        .param("id", order)
        .update();
  }

  private static List<String> ids(JsonNode orders) {
    List<String> ids = new ArrayList<>();
    orders.forEach(order -> ids.add(order.get("id").asString()));
    return ids;
  }

  @Test
  void badCursorsAndSizes_areRefused() {
    Tenant tenant = newTenant();
    ApiSession owner = signedIn(tenant, Role.OWNER);

    owner
        .get("%s?cursor=bm8tc2VwYXJhdG9y".formatted(PATH))
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("ORDER_CURSOR_INVALID");
    owner
        .get("%s?size=101".formatted(PATH))
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("VALIDATION_FAILED");
  }

  private UUID order(Tenant tenant, UUID location, UUID customer, String number) {
    return stripeOrders.save(
        tenant, cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, number));
  }

  private ApiSession signedIn(Tenant tenant, Role role) {
    String email = newEmail();
    saveUser(tenant, email, role);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private static JsonNode read(ApiSession session, String path) {
    return JsonMapper.shared()
        .readTree(
            session.get(path).expectStatus().isOk().expectBody().returnResult().getResponseBody());
  }
}
