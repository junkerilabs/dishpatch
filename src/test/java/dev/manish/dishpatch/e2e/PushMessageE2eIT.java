package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.awaitility.Awaitility.await;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderPlaced;
import dev.manish.dishpatch.order.OrderSource;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.application.GuestOrders;
import dev.manish.dishpatch.order.application.OrderStatuses;
import dev.manish.dishpatch.order.application.OrderStatuses.Why;
import dev.manish.dishpatch.order.domain.OrderCustomer;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.pricing.OrderChannel;
import dev.manish.dishpatch.printing.OrderPrintFailed;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.TestStaff;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Messages to phones over real HTTP, with Expo's push service stubbed (KAN-371, KAN-414): a diner
 * hears about their own order until they sign out, a guest about the one order whose link they
 * have, and the team about what each of them chose. A push service that is down holds nothing up.
 */
class PushMessageE2eIT extends ApiE2eTest {

  private static final String MY_PHONES = "/api/v1/me/phones";
  private static final String PREFERENCES = "/api/v1/me/push-preferences";

  @Autowired private StripeStub.StripeAccounts stripeAccounts;
  @Autowired private StripeStub.Orders stripeOrders;
  @Autowired private OrderStatuses statuses;
  @Autowired private GuestOrders guestOrders;
  @Autowired private ApplicationEventPublisher events;
  @Autowired private TransactionTemplate transactions;
  @Autowired private DataSource dataSource;

  private Tenant tenant;
  private UUID location;
  private StaffMember staff;

  @BeforeEach
  void openRestaurant() {
    tenant = newTenant();
    location = stripeAccounts.saveLocation(tenant);
    staff = StaffMember.owner(saveUser(tenant, newEmail(), Role.OWNER).getId());
  }

  @Test
  void aDiner_hearsAboutTheirOrder_onTheirPhone_untilTheySignOut() {
    Account diner = account(Role.CUSTOMER);
    String phone = ExpoPushStub.phone();
    String id = register(diner.session(), "CUSTOMER", phone);
    assertThat(register(diner.session(), "CUSTOMER", phone)).isEqualTo(id);
    UUID order = order(diner.id());

    move(order, OrderStatus.CONFIRMED, 0);
    JsonNode accepted = ExpoPushStub.await(phone, 1).getFirst();
    assertThat(accepted.get("title").asString()).isEqualTo(tenant.getName());
    assertThat(accepted.get("body").asString())
        .isEqualTo("Order %s is accepted.".formatted(number(order)));
    assertThat(accepted.get("data").get("kind").asString()).isEqualTo("ORDER_ACCEPTED");
    assertThat(accepted.get("sound").asString()).isEqualTo("default");
    assertThat(accepted.has("channelId")).isFalse();
    assertThat(accepted.get("data").get("id").asString()).isEqualTo(order.toString());

    move(order, OrderStatus.OUT_FOR_DELIVERY, 1);
    assertThat(ExpoPushStub.await(phone, 2).getLast().get("body").asString())
        .isEqualTo("Order %s is on its way.".formatted(number(order)));

    move(order, OrderStatus.DELIVERED, 2);
    UUID next = order(diner.id());
    move(next, OrderStatus.CONFIRMED, 0);
    ExpoPushStub.await(phone, 3);
    // An app can still do so once nobody is signed in on it.
    remove(browser(tenant), id);
    move(next, OrderStatus.CANCELLED, 1);
    awaitSent(next);
    assertThat(ExpoPushStub.sentTo(phone)).hasSize(3);
  }

  @Test
  void aPhone_belongsToWhoeverSignedInLast_andIsForgottenOnceTheAppIsGone() {
    Account first = account(Role.CUSTOMER);
    Account second = account(Role.CUSTOMER);
    String phone = ExpoPushStub.phone();
    String firstId = register(first.session(), "CUSTOMER", phone);
    register(second.session(), "CUSTOMER", phone);
    // The first person's app was offline when they left, and removes only what was theirs.
    remove(browser(tenant), firstId);
    UUID firsts = order(first.id());
    move(firsts, OrderStatus.CONFIRMED, 0);
    awaitSent(firsts);
    assertThat(ExpoPushStub.sentTo(phone)).isEmpty();

    String gone = ExpoPushStub.phoneWithoutTheApp();
    register(first.session(), "CUSTOMER", gone);
    move(firsts, OrderStatus.OUT_FOR_DELIVERY, 1);
    ExpoPushStub.await(gone, 1);
    await().atMost(Duration.ofSeconds(30)).until(() -> phonesOf(first.id()) == 0);
    assertThat(phonesOf(second.id())).isEqualTo(1);

    // Signing out everywhere ends the messages too.
    second.session().post("/api/v1/auth/logout-all", null).expectStatus().isNoContent();
    assertThat(phonesOf(second.id())).isZero();
  }

  @Test
  void aGuest_hearsAboutTheOneOrderTheirLinkOpens() {
    UUID order = guestOrder("PM-1");
    final UUID other = guestOrder("PM-2");
    String token = TwoTenants.as(tenant, () -> guestOrders.issueLink(order));
    ApiSession guest = browser(tenant);
    String phone = ExpoPushStub.phone();
    Map<String, String> request = Map.of("pushToken", phone);

    guest.post(phones("%sx".formatted(token)), request).expectStatus().isNotFound();
    browser(newTenant()).post(phones(token), request).expectStatus().isNotFound();
    guest.post(phones(token), Map.of("pushToken", "nonsense")).expectStatus().isBadRequest();
    guest.post(phones(token), request).expectStatus().isOk();

    move(other, OrderStatus.CONFIRMED, 0);
    awaitSent(other);
    assertThat(ExpoPushStub.sentTo(phone)).isEmpty();
    move(order, OrderStatus.CONFIRMED, 0);
    JsonNode accepted = ExpoPushStub.await(phone, 1).getFirst();
    assertThat(accepted.get("body").asString()).isEqualTo("Order PM-1 is accepted.");
    assertThat(accepted.toString()).doesNotContain(OrderFixtures.GUEST_EMAIL).doesNotContain("Ana");

    move(order, OrderStatus.CANCELLED, 1);
    assertThat(ExpoPushStub.await(phone, 2).getLast().get("body").asString())
        .isEqualTo("Order PM-1 is cancelled.");
    await().atMost(Duration.ofSeconds(30)).until(() -> phonesOfOrder(order) == 0);

    // The guest can stop them as well.
    String otherToken = TwoTenants.as(tenant, () -> guestOrders.issueLink(other));
    String id = idOf(guest.post(phones(otherToken), request));
    remove(browser(newTenant()), id);
    assertThat(phonesOfOrder(other)).isEqualTo(1);
    remove(guest, id);
    assertThat(phonesOfOrder(other)).isZero();
    guest
        .post(phones(token), request)
        .expectStatus()
        .isEqualTo(409)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("ORDER_OVER");
  }

  @Test
  void theTeam_hearsAboutWhatEachChose_whereTheyWork_outsideTheirQuietHours() {
    Account cook = staffAt(location);
    Account host = staffAt(location);
    String cooksPhone = ExpoPushStub.phone();
    String hostsPhone = ExpoPushStub.phone();
    register(cook.session(), "STAFF", cooksPhone);
    register(host.session(), "STAFF", hostsPhone);
    cook.session()
        .get(PREFERENCES)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.locations.length()")
        .isEqualTo(0);
    choose(cook, location, List.of("NEW_ORDER", "PRINT_FAILED"), null).expectStatus().isOk();
    choose(
            host,
            location,
            List.of("NEW_ORDER"),
            Map.of("startsAt", "00:00:00", "endsAt", "23:59:59.999", "timeZone", "UTC"))
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.quietHours.timeZone")
        .isEqualTo("UTC");

    UUID order = guestOrder("PM-3");
    publish(new OrderPlaced(order, location, Instant.now(), OrderChannel.WEBSITE));
    publish(new OrderPrintFailed(order, location));
    List<JsonNode> messages = ExpoPushStub.await(cooksPhone, 2);
    assertThat(messages)
        .extracting(message -> message.get("title").asString())
        .containsExactlyInAnyOrder("New order PM-3", "Order PM-3 did not print");
    assertThat(messages)
        .as("a new order has its own sound: a file on an iPhone, a channel on Android")
        .extracting(
            message -> message.get("sound").asString(),
            message -> message.path("channelId").asString("none"))
        .containsExactlyInAnyOrder(tuple("new-order.wav", "new-order"), tuple("default", "none"));
    assertThat(messages)
        .allSatisfy(message -> assertThat(message.get("body").asString()).startsWith("Delivery, "));
    awaitSent(order);
    assertThat(ExpoPushStub.sentTo(hostsPhone)).isEmpty();

    // Someone who moved to another location hears nothing more of this one.
    JdbcClient.create(dataSource)
        .sql("delete from user_locations where user_id = :id")
        .param("id", cook.id())
        .update();
    UUID later = guestOrder("PM-4");
    publish(new OrderPlaced(later, location, Instant.now(), OrderChannel.WEBSITE));
    awaitSent(later);
    assertThat(ExpoPushStub.sentTo(cooksPhone)).hasSize(2);
  }

  @Test
  void choices_areOnlyForOnesOwnLocations_andDisputesOnlyForOwners() {
    Account cook = staffAt(location);
    UUID elsewhere = stripeAccounts.saveUnconnectedLocation(tenant);
    choose(cook, elsewhere, List.of("NEW_ORDER"), null)
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("LOCATION_NOT_ASSIGNED");
    choose(cook, location, List.of("CARD_DISPUTE"), null)
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("PUSH_EVENT_OWNERS_ONLY");
    choose(
            cook,
            location,
            List.of(),
            Map.of("startsAt", "22:00:00", "endsAt", "07:00:00", "timeZone", "Mars/Base"))
        .expectStatus()
        .isBadRequest();
    Account owner = account(Role.OWNER);
    choose(owner, UUID.randomUUID(), List.of("NEW_ORDER"), null).expectStatus().isNotFound();
    choose(owner, elsewhere, List.of("CARD_DISPUTE"), null).expectStatus().isOk();
  }

  @Test
  void aPushServiceThatIsDown_holdsNoOrderUp() {
    Account diner = account(Role.CUSTOMER);
    String phone = ExpoPushStub.phoneDuringAnOutage();
    register(diner.session(), "CUSTOMER", phone);
    UUID order = order(diner.id());

    move(order, OrderStatus.CONFIRMED, 0);
    ExpoPushStub.await(phone, 1);
    move(order, OrderStatus.OUT_FOR_DELIVERY, 1);

    // The message waits for its next try, and the phone stays registered.
    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() ->
            assertThat(
                    JdbcClient.create(dataSource)
                        .sql(
                            """
                            select consecutive_failures from scheduled_tasks
                             where task_name = 'notification-push' and task_instance = :id
                               and not picked\
                            """)
                        .param("id", "%s-ORDER_ACCEPTED".formatted(order))
                        .query(Integer.class)
                        .single())
                .isEqualTo(1));
    assertThat(phonesOf(diner.id())).isEqualTo(1);
  }

  private record Account(UUID id, ApiSession session) {}

  private Account account(Role role) {
    String email = newEmail();
    UUID id = saveUser(tenant, email, role).getId();
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return new Account(id, session);
  }

  private Account staffAt(UUID place) {
    Account account = account(Role.STAFF);
    TestStaff.assign(JdbcClient.create(dataSource), tenant.getId(), account.id(), place);
    return account;
  }

  private static ResponseSpec choose(
      Account person, UUID place, List<String> chosen, Map<String, String> quietHours) {
    List<Map<String, Object>> locations = List.of(Map.of("locationId", place, "events", chosen));
    return person
        .session()
        .send(
            HttpMethod.PUT,
            PREFERENCES,
            quietHours == null
                ? Map.of("locations", locations)
                : Map.of("locations", locations, "quietHours", quietHours),
            headers -> {});
  }

  private static String register(ApiSession session, String app, String phone) {
    return idOf(session.post(MY_PHONES, Map.of("app", app, "pushToken", phone)));
  }

  private static String idOf(ResponseSpec registered) {
    byte[] body = registered.expectStatus().isOk().expectBody().returnResult().getResponseBody();
    return JsonMapper.builder().build().readTree(body).get("id").asString();
  }

  private static void remove(ApiSession session, String id) {
    session
        .send(HttpMethod.DELETE, "/api/v1/phones/%s".formatted(id), null, headers -> {})
        .expectStatus()
        .isNoContent();
  }

  private static String phones(String token) {
    return "/api/v1/orders/lookup/%s/phones".formatted(token);
  }

  private UUID order(UUID customer) {
    String number = "PM-%s".formatted(UUID.randomUUID().toString().substring(0, 8));
    return stripeOrders.save(
        tenant, cola -> OrderFixtures.customerDelivery(location, customer, cola, number));
  }

  private UUID guestOrder(String number) {
    OrderCustomer guest = new OrderCustomer.Guest("Ana", OrderFixtures.GUEST_EMAIL, "+12125550123");
    UUID order =
        stripeOrders.save(
            tenant,
            cola ->
                OrderFixtures.from(
                    OrderFixtures.customerDelivery(location, UUID.randomUUID(), cola, number),
                    guest,
                    OrderSource.APP));
    // A link works for 30 days after the order, so the fixture's order is moved to today.
    JdbcClient.create(dataSource)
        .sql("update orders set placed_at = now() where id = :id")
        .param("id", order)
        .update();
    return order;
  }

  private void move(UUID order, OrderStatus to, long version) {
    TwoTenants.as(
        tenant,
        () ->
            statuses.changeByStaff(
                order,
                to,
                IfMatch.require(IfMatch.etag(version).formattedTag()),
                new Why("", Optional.empty()),
                staff));
  }

  private void publish(Object event) {
    TwoTenants.as(
        tenant,
        () -> {
          transactions.executeWithoutResult(tx -> events.publishEvent(event));
          return null;
        });
  }

  /** Waits until every message about an order went out, but for its receipts. */
  private void awaitSent(UUID order) {
    await()
        .atMost(Duration.ofSeconds(30))
        .until(() ->
            count(
                    "select count(*) from scheduled_tasks where task_name = 'notification-push' and"
                        + " task_instance like :id || '%'",
                    order.toString())
                == 0);
  }

  private long phonesOf(UUID user) {
    return count("select count(*) from push_phones where user_id = cast(:id as uuid)", user + "");
  }

  private long phonesOfOrder(UUID order) {
    return count("select count(*) from push_phones where order_id = cast(:id as uuid)", order + "");
  }

  private long count(String sql, String id) {
    return JdbcClient.create(dataSource).sql(sql).param("id", id).query(Long.class).single();
  }

  private String number(UUID order) {
    return JdbcClient.create(dataSource)
        .sql("select order_number from orders where id = :id")
        .param("id", order)
        .query(String.class)
        .single();
  }
}
