package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.order.OrderDeliveryChanged;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.OrderStatus;
import dev.manish.dishpatch.order.TestOrders;
import dev.manish.dishpatch.order.application.GuestOrders;
import dev.manish.dishpatch.order.application.KitchenTickets;
import dev.manish.dishpatch.order.application.LiveOrderProperties;
import dev.manish.dishpatch.order.application.OrderPlacement;
import dev.manish.dishpatch.order.application.OrderStatuses;
import dev.manish.dishpatch.order.application.PhoneCalls;
import dev.manish.dishpatch.order.application.PhoneCalls.LineEvent;
import dev.manish.dishpatch.order.application.PhoneCalls.LineEventType;
import dev.manish.dishpatch.platform.api.TenantFilter;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.shared.security.StaffMember;
import dev.manish.dishpatch.support.TestExtras;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import dev.manish.dishpatch.support.TwoTenants;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Live order streams over real HTTP (KAN-107): staff follow their location, customers and guests
 * their own order, a client that connects again hears what it missed, and nobody hears of an order
 * they may not read.
 */
class LiveOrderE2eIT extends ApiE2eTest {

  @Autowired private ApplicationContext beans;
  @Autowired private DataSource dataSource;
  @Autowired private TransactionTemplate transactions;
  @Autowired private OrderStatuses statuses;
  @Autowired private GuestOrders guestOrders;
  @Autowired private PhoneCalls calls;
  @Autowired private ApplicationEventPublisher events;
  @Autowired private LiveOrderProperties settings;
  @LocalServerPort private int port;

  private final HttpClient http = HttpClient.newHttpClient();
  private Tenant tenant;
  private UUID location;

  @BeforeEach
  void openRestaurant() {
    tenant = newTenant();
    location = TestLocations.insert(JdbcClient.create(dataSource), tenant.getId());
    TestExtras.turnOn(JdbcClient.create(dataSource), location);
  }

  @AfterEach
  void closeConnections() {
    http.shutdownNow();
  }

  @Test
  void staff_hearOfEveryChangeAtTheirLocation_asItHappens() throws Exception {
    Events feed = open(tenant, locationFeed(location), staffToken(tenant, location), null);
    assertThat(feed.next().name()).isEqualTo("ready");

    UUID order = paidOrder("LV-1");
    Event placed = feed.next();
    assertThat(placed.name()).isEqualTo("order-changed");
    assertThat(placed.data().get("orderId").asString()).isEqualTo(order.toString());
    assertThat(placed.data().get("locationId").asString()).isEqualTo(location.toString());
    assertThat(placed.data().get("change").asString()).isEqualTo("PLACED");
    assertThat(placed.data().get("status").asString()).isEqualTo("PENDING");
    assertThat(placed.data().get("channel").asString()).isEqualTo("WEBSITE");
    assertThat(placed.data().get("awaitsPayment").asBoolean()).isTrue();
    assertThat(placed.raw()).doesNotContain(OrderFixtures.GUEST_EMAIL);

    move(order, OrderStatus.CONFIRMED);
    Event confirmed = feed.next();
    assertThat(confirmed.data().get("change").asString()).isEqualTo("STATUS");
    assertThat(confirmed.data().get("status").asString()).isEqualTo("CONFIRMED");

    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> {
              events.publishEvent(
                  new OrderDeliveryChanged(order, location, "PICKED_UP", Instant.now()));
              return true;
            }));
    Event delivery = feed.next();
    assertThat(delivery.data().get("change").asString()).isEqualTo("DELIVERY");
    assertThat(delivery.data().get("deliveryStatus").asString()).isEqualTo("PICKED_UP");
    assertThat(delivery.data().has("status")).isFalse();
  }

  /** One screen marks a line; the others hear of it, at once or when they connect again. */
  @Test
  void kitchenScreens_hearOfEachOthersMarks_andCustomersDoNot() throws Exception {
    UUID order = paidOrder("LV-K");
    move(order, OrderStatus.CONFIRMED);
    String token = staffToken(tenant, location);
    Events screen = open(tenant, locationFeed(location), token, null);
    final String lastId = screen.next().id();
    Events ofOrder = open(tenant, orderFeed(order), token, null);
    ofOrder.next();

    touchTicket(order);
    Event marked = screen.next();
    assertThat(marked.data().get("change").asString()).isEqualTo("KITCHEN");
    assertThat(marked.data().get("orderId").asString()).isEqualTo(order.toString());
    screen.close();
    // The next thing the order's own stream says is its status, not what the kitchen did.
    move(order, OrderStatus.PREPARING);
    assertThat(ofOrder.next().data().get("change").asString()).isEqualTo("STATUS");

    touchTicket(order);
    Events again = open(tenant, locationFeed(location), token, lastId);
    assertThat(again.next().data().get("orderId").asString()).isEqualTo(order.toString());
  }

  /** A till hears that the phone rings, and nothing of who calls. */
  @Test
  void staff_hearOfCallsToTheirLocation_withoutTheCaller() throws Exception {
    TwoTenants.as(
        tenant,
        () -> {
          calls.turn(location, true);
          return true;
        });
    Events feed = open(tenant, locationFeed(location), staffToken(tenant, location), null);
    feed.next();

    TwoTenants.as(
        tenant,
        () -> {
          calls.heard(
              location,
              new LineEvent(
                  LineEventType.RINGING,
                  Optional.empty(),
                  Optional.of("+12125550123"),
                  Optional.of("Ana"),
                  Optional.empty()));
          return true;
        });

    Event rings = feed.next();
    assertThat(rings.name()).isEqualTo("call-changed");
    assertThat(rings.data().get("locationId").asString()).isEqualTo(location.toString());
    assertThat(rings.data().get("ringing").asBoolean()).isTrue();
    assertThat(rings.data().hasNonNull("callId")).isTrue();
    assertThat(rings.raw()).doesNotContain("+12125550123", "Ana");
  }

  /** Each paired device counts for itself, whatever the others hold (KAN-383). */
  @Test
  void kitchenScreensAndOneTill_followOneLocation_andOneScreenOpensOnlySoMany() throws Exception {
    allowDevices(6);
    String email = newEmail();
    saveUser(tenant, email, Role.OWNER);
    ApiSession owner = browser(tenant);
    owner.signIn(email, PASSWORD);
    List<String> screens =
        IntStream.rangeClosed(1, 6)
            .mapToObj(number ->
                device(owner, "Screen %d".formatted(number), number == 6 ? "TILL" : "KITCHEN"))
            .toList();
    List<Events> feeds = new ArrayList<>();
    for (String screen : screens) {
      feeds.add(open(tenant, locationFeed(location), screen, null));
      assertThat(feeds.getLast().next().name()).isEqualTo("ready");
    }

    UUID order = paidOrder("LV-6");

    for (Events feed : feeds) {
      Event placed = feed.next();
      assertThat(placed.data().get("orderId").asString()).isEqualTo(order.toString());
      assertThat(placed.raw()).doesNotContain(OrderFixtures.GUEST_EMAIL, "+12125550123");
    }
    for (int more = 1; more < settings.maxStreamsPerDevice(); more++) {
      open(tenant, locationFeed(location), screens.getFirst(), null);
    }
    assertThat(status(tenant, locationFeed(location), screens.getFirst())).isEqualTo(429);
    open(tenant, locationFeed(location), screens.getLast(), null);
  }

  /** Lets the location have more than the standard number of devices. */
  private void allowDevices(int limit) {
    JdbcClient.create(dataSource)
        .sql(
            """
            INSERT INTO device_limits (id, tenant_id, location_id, max_devices)
            VALUES (:id, :tenantId, :locationId, :limit)
            """)
        .param("id", UUID.randomUUID())
        .param("tenantId", tenant.getId())
        .param("locationId", location)
        .param("limit", limit)
        .update();
  }

  /** Pairs a kitchen screen and returns its access token. */
  private String device(ApiSession owner, String name, String kind) {
    byte[] paired =
        owner
            .post(
                "/api/v1/admin/locations/%s/devices".formatted(location),
                Map.of("name", name, "kind", kind))
            .expectStatus()
            .isCreated()
            .expectBody()
            .returnResult()
            .getResponseBody();
    String credential = JsonMapper.shared().readTree(paired).get("credential").asString();
    ApiSession screen = browser(tenant);
    screen.post("/api/v1/auth/device", Map.of("credential", credential)).expectStatus().isOk();
    return screen.accessToken();
  }

  @Test
  void clientThatConnectsAgain_hearsWhatItMissed_orIsToldToReload() throws Exception {
    String token = staffToken(tenant, location);
    Events before = open(tenant, locationFeed(location), token, null);
    String lastId = before.next().id();
    before.close();
    UUID order = paidOrder("LV-2");
    move(order, OrderStatus.CONFIRMED);

    Events again = open(tenant, locationFeed(location), token, lastId);
    Event missed = again.next();
    assertThat(missed.data().get("change").asString()).isEqualTo("MISSED");
    assertThat(missed.data().get("orderId").asString()).isEqualTo(order.toString());
    assertThat(missed.data().get("status").asString()).isEqualTo("CONFIRMED");
    assertThat(again.next().name()).isEqualTo("ready");

    assertThat(open(tenant, locationFeed(location), token, "2020-01-01T00:00:00Z").next().name())
        .isEqualTo("reload");
    assertThat(open(tenant, locationFeed(location), token, "not ours").next().name())
        .isEqualTo("reload");
  }

  @Test
  void guestsAndCustomers_hearOnlyOfTheirOwnOrder() throws Exception {
    UUID guestOrder = paidOrder("LV-3");
    String link = TwoTenants.as(tenant, () -> guestOrders.issueLink(guestOrder));
    JdbcClient.create(dataSource)
        .sql("update orders set placed_at = now() where id = :id")
        .param("id", guestOrder)
        .update();
    String email = newEmail();
    User customer = saveUser(tenant, email, Role.CUSTOMER);
    UUID customerOrder = customerOrder(customer.getId());
    String customerToken = browser(tenant).signIn(email, PASSWORD);

    Events guest = open(tenant, "/api/v1/orders/lookup/%s/events".formatted(link), null, null);
    Events own = open(tenant, orderFeed(customerOrder), customerToken, null);
    assertThat(guest.next().name()).isEqualTo("ready");
    assertThat(own.next().name()).isEqualTo("ready");

    move(guestOrder, OrderStatus.CONFIRMED);
    move(customerOrder, OrderStatus.CANCELLED);

    assertThat(guest.next().data().get("orderId").asString()).isEqualTo(guestOrder.toString());
    Event cancelled = own.next();
    assertThat(cancelled.data().get("orderId").asString()).isEqualTo(customerOrder.toString());
    assertThat(cancelled.data().get("status").asString()).isEqualTo("CANCELLED");
    assertThat(status(tenant, orderFeed(guestOrder), customerToken)).isEqualTo(404);
  }

  @Test
  void operator_followsTheLocation_untilTheyLeave() throws Exception {
    ApiSession operator = inside(tenant, OperatorRole.SUPPORT);
    Events feed = open(tenant, locationFeed(location), operator.accessToken(), null);
    assertThat(feed.next().name()).isEqualTo("ready");
    UUID order = paidOrder("LV-5");
    assertThat(feed.next().data().get("orderId").asString()).isEqualTo(order.toString());

    operator
        .send(HttpMethod.DELETE, "/api/v1/operator-access", null, headers -> {})
        .expectStatus()
        .isNoContent();
    move(order, OrderStatus.CONFIRMED);

    assertThat(feed.rest()).as("what came after they left").isEmpty();
  }

  @Test
  void otherCallers_getNoStream() throws Exception {
    final UUID order = paidOrder("LV-4");
    String link = TwoTenants.as(tenant, () -> guestOrders.issueLink(order));
    Tenant other = newTenant();
    UUID otherLocation = TestLocations.insert(JdbcClient.create(dataSource), other.getId());
    String otherOwner = ownerToken(other);
    String owner = ownerToken(tenant);

    // Another restaurant's owner acts at every location of their own and at none of this one's.
    assertThat(status(other, locationFeed(location), otherOwner)).isEqualTo(404);
    assertThat(status(other, orderFeed(order), otherOwner)).isEqualTo(404);
    assertThat(status(other, "/api/v1/orders/lookup/%s/events".formatted(link), null))
        .isEqualTo(404);
    assertThat(status(tenant, locationFeed(otherLocation), owner)).isEqualTo(404);
    // Staff of another location of the same restaurant.
    UUID second = TestLocations.insert(JdbcClient.create(dataSource), tenant.getId());
    assertThat(status(tenant, locationFeed(location), staffToken(tenant, second))).isEqualTo(403);
    // Nobody signed in, and a link that opens nothing.
    assertThat(status(tenant, locationFeed(location), null)).isEqualTo(401);
    assertThat(status(tenant, orderFeed(order), null)).isEqualTo(401);
    assertThat(status(tenant, "/api/v1/orders/lookup/nothing/events", null)).isEqualTo(404);
  }

  /** A guest's order that is already paid for, so staff can accept it. */
  private UUID paidOrder(String number) {
    UUID order = TestOrders.place(beans, tenant.getId(), location, number);
    JdbcClient.create(dataSource)
        .sql("update orders set payment_status = 'PAID' where id = :id")
        .param("id", order)
        .update();
    return order;
  }

  /** A customer's order of the cola that {@link #paidOrder} put on the menu. */
  private UUID customerOrder(UUID customerId) {
    UUID cola =
        JdbcClient.create(dataSource)
            .sql("select id from menu_items where tenant_id = :tenant and name = 'Cola'")
            .param("tenant", tenant.getId())
            .query(UUID.class)
            .single();
    return TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status ->
                beans
                    .getBean(OrderPlacement.class)
                    .place(
                        OrderFixtures.customerPickupPaidOnline(location, customerId, cola, "LV-C"))
                    .getId()));
  }

  private void move(UUID order, OrderStatus to) {
    TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status -> statuses.changeBySystem(order, to, "live order test")));
  }

  /** Recalls a ticket that is on the board: the kitchen touched it, and its status stays. */
  private void touchTicket(UUID order) {
    TwoTenants.as(
        tenant,
        () ->
            beans
                .getBean(KitchenTickets.class)
                .recall(
                    StaffMember.owner(UUID.randomUUID()),
                    location,
                    order,
                    Optional.empty(),
                    Optional.empty()));
  }

  private String staffToken(Tenant restaurant, UUID worksAt) {
    String email = newEmail();
    User staff = saveUser(restaurant, email, Role.STAFF);
    TestStaff.assign(JdbcClient.create(dataSource), restaurant.getId(), staff.getId(), worksAt);
    return browser(restaurant).signIn(email, PASSWORD);
  }

  private String ownerToken(Tenant restaurant) {
    String email = newEmail();
    saveUser(restaurant, email, Role.OWNER);
    return browser(restaurant).signIn(email, PASSWORD);
  }

  private static String locationFeed(UUID locationId) {
    return "/api/v1/locations/%s/order-events".formatted(locationId);
  }

  private static String orderFeed(UUID orderId) {
    return "/api/v1/orders/%s/events".formatted(orderId);
  }

  private int status(Tenant restaurant, String path, String token) throws Exception {
    HttpResponse<InputStream> response = send(restaurant, path, token, null);
    try (InputStream body = response.body()) {
      if (response.statusCode() != 200) {
        assertThat(response.headers().firstValue("Content-Type"))
            .contains("application/problem+json");
        assertThat(JsonMapper.shared().readTree(body.readAllBytes()).hasNonNull("code")).isTrue();
      }
    }
    return response.statusCode();
  }

  private Events open(Tenant restaurant, String path, String token, String lastEventId)
      throws Exception {
    HttpResponse<InputStream> response = send(restaurant, path, token, lastEventId);
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.headers().firstValue("Content-Type").orElseThrow())
        .startsWith("text/event-stream");
    return new Events(response.body());
  }

  private HttpResponse<InputStream> send(
      Tenant restaurant, String path, String token, String lastEventId) throws Exception {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:%d%s".formatted(port, path)))
            .timeout(Duration.ofSeconds(20))
            .header("Accept", "text/event-stream")
            .header(TenantFilter.HEADER, restaurant.getSlug());
    if (token != null) {
      request.header("Authorization", "Bearer %s".formatted(token));
    }
    if (lastEventId != null) {
      request.header("Last-Event-ID", lastEventId);
    }
    return http.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
  }

  /** One server-sent event. */
  private record Event(String name, String id, String raw) {

    JsonNode data() {
      return JsonMapper.shared().readTree(raw);
    }
  }

  /** Reads a stream's events as they arrive. */
  private static final class Events implements AutoCloseable {

    private final InputStream body;
    private final BlockingQueue<Event> arrived = new LinkedBlockingQueue<>();
    private final CountDownLatch ended = new CountDownLatch(1);

    Events(InputStream body) {
      this.body = body;
      Thread.ofVirtual().start(this::read);
    }

    Event next() throws InterruptedException {
      Event event = arrived.poll(10, TimeUnit.SECONDS);
      assertThat(event).as("the next event").isNotNull();
      return event;
    }

    /** Waits for the server to end the stream, and returns the events nobody read yet. */
    List<Event> rest() throws InterruptedException {
      assertThat(ended.await(10, TimeUnit.SECONDS)).as("the stream ended").isTrue();
      return List.copyOf(arrived);
    }

    @Override
    public void close() {
      try {
        body.close();
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }

    private void read() {
      try (BufferedReader lines =
          new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
        String name = "";
        String id = "";
        String data = "";
        for (String line = lines.readLine(); line != null; line = lines.readLine()) {
          if (line.startsWith("event:")) {
            name = line.substring("event:".length()).strip();
          } else if (line.startsWith("id:")) {
            id = line.substring("id:".length()).strip();
          } else if (line.startsWith("data:")) {
            data = line.substring("data:".length()).strip();
          } else if (line.isEmpty()) {
            arrived.add(new Event(name, id, data));
          }
        }
      } catch (IOException closed) {
        // The test, or the server at the end of the run, closed the connection.
      } finally {
        ended.countDown();
      }
    }
  }
}
