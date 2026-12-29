package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;
import static org.awaitility.Awaitility.await;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.application.SalesDays;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Currency;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The sales report over real HTTP (KAN-316): hours and weekdays in the location's time zone, only
 * real sales, returning guests with and without an account, and managers kept to their locations.
 */
class SalesReportE2eIT extends ApiE2eTest {

  private static final String PATH = "/api/v1/orders/analytics/summary";
  private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

  @Autowired private StripeStub.Orders stripeOrders;
  @Autowired private LocationRepository locations;
  @Autowired private TransactionTemplate transactions;
  @Autowired private DataSource dataSource;
  @Autowired private SalesDays salesDays;

  @Test
  void ownerSeesWhenTheySell_whatSells_andWhoComesBack() {
    Tenant tenant = newTenant();
    UUID location = saveLocation(tenant, "main");
    String regularEmail = newEmail();
    UUID regular = saveUser(tenant, regularEmail, Role.CUSTOMER).getId();
    // A regular with an account the Thursday before, who comes back as a guest on Saturday.
    delivery(tenant, location, regular, "2026-03-12T16:00:00Z");
    UUID asGuest = delivery(tenant, location, regular, "2026-03-14T17:00:00Z");
    update(
        """
        update orders set customer_id = null, guest_name = 'Ana', guest_email = :email,
                          guest_phone = '+12125550123'
         where id = :id
        """,
        asGuest,
        "email",
        regularEmail);
    taxed(asGuest, "0.20");
    UUID second = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    // 03:30 UTC on Sunday is still 23:30 on Saturday in New York.
    UUID late = delivery(tenant, location, second, "2026-03-15T03:30:00Z");
    update(
        "update orders set coupon_id = :coupon, coupon_code = 'SAVE2' where id = :id",
        late,
        "coupon",
        OrderFixtures.saveCoupon(JdbcClient.create(dataSource), tenant.getId()));
    ready(tenant, late, "2026-03-15T03:50:00Z");
    ready(tenant, late, "2026-03-15T05:50:00Z");
    ready(
        tenant, delivery(tenant, location, second, "2026-03-15T15:00:00Z"), "2026-03-15T15:10:00Z");
    // Ready two hours after a guest asked for it two hours ahead is not two hours of cooking.
    UUID forLater = delivery(tenant, location, second, "2026-03-15T15:30:00Z");
    update(
        "update orders set requested_time = :time where id = :id",
        forLater,
        "time",
        Timestamp.from(Instant.parse("2026-03-15T17:30:00Z")));
    ready(tenant, forLater, "2026-03-15T17:30:00Z");
    UUID cancelled = delivery(tenant, location, second, "2026-03-15T16:00:00Z");
    update("update orders set status = :status where id = :id", cancelled, "status", "CANCELLED");
    taxed(cancelled, "0.90");
    UUID third = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    card(tenant, location, third, "2026-03-15T17:00:00Z");
    UUID paid = card(tenant, location, third, "2026-03-15T18:00:00Z");
    stripeOrders.paid(tenant, paid, "pi_%s".formatted(TestData.hex(24)));

    JsonNode report = read(signedIn(tenant, Role.OWNER), "2026-03-14", "2026-03-15");

    assertThat(report.get("previousFrom").asString()).isEqualTo("2026-03-12");
    assertThat(report.get("currencies")).hasSize(1);
    JsonNode usd = report.get("currencies").get(0);
    JsonNode totals = usd.get("totals");
    assertThat(totals.get("orders").asInt()).isEqualTo(5);
    assertThat(totals.get("sales").isString()).as("amounts are JSON strings").isTrue();
    assertAmount(totals.get("sales"), "28.70");
    assertAmount(totals.get("foodSales"), "12.50");
    assertAmount(totals.get("tax"), "0.20");
    assertAmount(totals.get("averageOrder"), "2.50");
    assertThat(totals.get("returningGuestOrders").asInt()).isEqualTo(3);
    assertThat(totals.get("newGuests").asInt()).isEqualTo(2);
    assertThat(totals.get("promoCodeOrders").asInt()).isEqualTo(1);
    assertThat(totals.get("cancelledOrders").asInt()).isEqualTo(1);
    assertThat(totals.get("averageMinutesToReady").asInt()).isEqualTo(15);
    assertThat(usd.get("previous").get("orders").asInt()).isEqualTo(1);
    assertThat(usd.get("previous").has("averageMinutesToReady")).isFalse();
    assertThat(usd.get("byHour").get(23).get("orders").asInt()).isEqualTo(1);
    assertThat(usd.get("byHour").get(13).get("orders").asInt()).isEqualTo(1);
    JsonNode saturday = usd.get("byWeekday").get(5);
    assertThat(saturday.get("weekday").asString()).isEqualTo("SATURDAY");
    assertThat(saturday.get("days").asInt()).isEqualTo(1);
    assertThat(saturday.get("orders").asInt()).isEqualTo(2);
    assertThat(usd.get("byWeekdayAndHour")).hasSize(4);
    assertThat(usd.get("byPaymentMethod").get(0).get("paymentMethod").asString())
        .isEqualTo("ONLINE");
    assertThat(usd.get("byPaymentMethod").get(0).get("orders").asInt()).isEqualTo(1);
    assertThat(usd.get("byFulfillment").get(1).get("fulfillment").asString()).isEqualTo("DELIVERY");
    assertThat(usd.get("byFulfillment").get(1).get("orders").asInt()).isEqualTo(4);
    JsonNode cola = usd.get("topByQuantity").get(0);
    assertThat(cola.get("name").asString()).isEqualTo("Cola");
    assertThat(cola.get("sold").asInt()).isEqualTo(5);
    assertAmount(cola.get("shareOfSales"), "1");
    assertThat(
            read(signedIn(newTenant(), Role.OWNER), "2026-03-14", "2026-03-15").get("currencies"))
        .as("another restaurant")
        .isEmpty();
  }

  /** The same report from the orders, from the summaries, and after a change (KAN-186). */
  @Test
  void summaries_giveTheSameReports_andFollowLateChanges() {
    Tenant tenant = newTenant();
    UUID location = saveLocation(tenant, "main");
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    UUID changed = delivery(tenant, location, customer, "2026-03-14T17:00:00Z");
    taxed(changed, "0.35");
    ready(tenant, changed, "2026-03-14T17:20:00Z");
    delivery(tenant, location, customer, "2026-03-15T03:30:00Z");
    card(tenant, location, customer, "2026-03-16T17:00:00Z");
    ApiSession owner = signedIn(tenant, Role.OWNER);
    JsonNode days = readDays(owner);
    assertThat(days.get("days")).isNotEmpty();
    JsonNode report = read(owner, "2026-03-12", "2026-03-17");

    TwoTenants.as(
        tenant,
        () -> {
          salesDays.repair();
          return null;
        });

    assertThat(staleDays(location)).isZero();
    assertSame(read(owner, "2026-03-12", "2026-03-17"), report);
    assertSame(readDays(owner), days);

    // The summary is what is read now: a change that goes around the application is not seen.
    update("update orders set status = :status where id = :id", changed, "status", "CONFIRMED");
    update(
        "update orders set tip = tip + :more, total = total + 1 where id = :id",
        changed,
        "more",
        new BigDecimal("1.00"));
    assertSame(readDays(owner), days);

    // One through the application is seen at once, and then added up again.
    owner
        .send(
            HttpMethod.PATCH,
            "/api/v1/orders/%s/status".formatted(changed),
            Map.of("status", "CANCELLED", "reason", "Never picked up"),
            headers -> headers.set(HttpHeaders.IF_MATCH, "\"0\""))
        .expectStatus()
        .is2xxSuccessful();
    JsonNode after = readDays(owner);
    assertThat(after.get("days").get(0).get("cancelledOrders").asInt()).isEqualTo(1);
    await().atMost(Duration.ofSeconds(60)).until(() -> staleDays(location) == 0);
    assertSame(readDays(owner), after);
  }

  /** Gives an order that had no tax some. */
  private void taxed(UUID order, String tax) {
    update(
        "update orders set tax = :tax, total = total + :tax where id = :id",
        order,
        "tax",
        new BigDecimal(tax));
  }

  /** The same answers, with an amount of nothing read as 0 or 0.00 alike. */
  private static void assertSame(JsonNode actual, JsonNode expected) {
    assertThat(actual.toString().replace("\"0.00\"", "\"0\""))
        .isEqualTo(expected.toString().replace("\"0.00\"", "\"0\""));
  }

  private long staleDays(UUID location) {
    return JdbcClient.create(dataSource)
        .sql("select count(*) from sales_days where location_id = :id and stale")
        .param("id", location)
        .query(Long.class)
        .single();
  }

  private static JsonNode readDays(ApiSession session) {
    return JsonMapper.shared()
        .readTree(
            session
                .get("/api/v1/orders/analytics?from=2026-03-12&to=2026-03-17")
                .expectStatus()
                .isOk()
                .expectBody()
                .returnResult()
                .getResponseBody());
  }

  @Test
  void aDayThatIsNotOver_stopsTheWeekBeforeAtTheSameTime() {
    Tenant tenant = newTenant();
    UUID location = saveLocation(tenant, "main");
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    Instant now = Instant.now();
    delivery(tenant, location, customer, now.toString());
    delivery(
        tenant, location, customer, now.minus(Duration.ofDays(7)).plusSeconds(2 * 3600).toString());
    String today = LocalDate.ofInstant(now, NEW_YORK).toString();

    JsonNode usd = read(signedIn(tenant, Role.OWNER), today, today).get("currencies").get(0);

    assertThat(usd.get("totals").get("orders").asInt()).isEqualTo(1);
    // At midnight in between, the day asked for is over and the whole day a week before counts.
    assumeThat(LocalDate.now(NEW_YORK)).hasToString(today);
    assertThat(usd.get("previous").get("orders").asInt()).as("later that day").isZero();
  }

  @Test
  void managersSeeOnlyTheirLocations_andStaffNothing() {
    Tenant tenant = newTenant();
    UUID mine = saveLocation(tenant, "mine");
    UUID other = saveLocation(tenant, "other");
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    delivery(tenant, other, customer, "2026-03-13T16:00:00Z");
    delivery(tenant, other, customer, "2026-03-14T16:00:00Z");
    delivery(tenant, mine, customer, "2026-03-14T17:00:00Z");
    String email = newEmail();
    UUID manager = saveUser(tenant, email, Role.MANAGER).getId();
    ApiSession owner = signedIn(tenant, Role.OWNER);
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/locations/%s/staff/%s".formatted(mine, manager),
            null,
            headers -> {})
        .expectStatus()
        .is2xxSuccessful();
    ApiSession boss = browser(tenant);
    boss.signIn(email, PASSWORD);

    JsonNode totals = read(boss, "2026-03-14", "2026-03-15").get("currencies").get(0).get("totals");

    assertThat(totals.get("orders").asInt()).isEqualTo(1);
    assertThat(totals.get("newGuests").asInt()).as("orders elsewhere stay unseen").isEqualTo(1);
    boss.get("%s?locationId=%s".formatted(PATH, other))
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("LOCATION_NOT_ASSIGNED");
    owner
        .get("%s?from=2026-03-15&to=2026-03-14".formatted(PATH))
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("REPORT_RANGE_INVALID");
    signedIn(tenant, Role.STAFF).get(PATH).expectStatus().isForbidden();
  }

  private UUID delivery(Tenant tenant, UUID location, UUID customer, String at) {
    return order(
        tenant,
        cola -> OrderFixtures.customerDelivery(location, customer, cola, TestData.hex(8)),
        at);
  }

  private UUID card(Tenant tenant, UUID location, UUID customer, String at) {
    return order(
        tenant,
        cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, TestData.hex(8)),
        at);
  }

  private UUID order(Tenant tenant, Function<UUID, NewOrder> order, String at) {
    UUID id = stripeOrders.save(tenant, order);
    update(
        "update orders set placed_at = :at where id = :id",
        id,
        "at",
        Timestamp.from(Instant.parse(at)));
    return id;
  }

  private void ready(Tenant tenant, UUID order, String at) {
    JdbcClient.create(dataSource)
        .sql(
            """
            insert into order_status_history (id, tenant_id, order_id, from_status, to_status,
                                              changed_at)
            values (:id, :tenantId, :orderId, 'PREPARING', 'READY', :at)
            """)
        .param("id", UUID.randomUUID())
        .param("tenantId", tenant.getId())
        .param("orderId", order)
        .param("at", Timestamp.from(Instant.parse(at)))
        .update();
  }

  private void update(String sql, UUID id, String name, Object value) {
    JdbcClient.create(dataSource).sql(sql).param("id", id).param(name, value).update();
  }

  private UUID saveLocation(Tenant tenant, String slug) {
    return TwoTenants.as(
        tenant,
        () ->
            transactions.execute(status ->
                locations
                    .save(
                        new Location(
                            slug,
                            slug,
                            new PostalAddress(
                                "1 Main St", null, "Springfield", "NY", "10001", "US"),
                            "+12125550123",
                            NEW_YORK,
                            Currency.getInstance("USD"),
                            "%s-".formatted(slug.toUpperCase(Locale.ROOT))))
                    .getId()));
  }

  private ApiSession signedIn(Tenant tenant, Role role) {
    String email = newEmail();
    saveUser(tenant, email, role);
    ApiSession session = browser(tenant);
    session.signIn(email, PASSWORD);
    return session;
  }

  private static void assertAmount(JsonNode amount, String expected) {
    assertThat(new BigDecimal(amount.asString())).isEqualByComparingTo(expected);
  }

  private static JsonNode read(ApiSession session, String from, String to) {
    return JsonMapper.shared()
        .readTree(
            session
                .get("%s?from=%s&to=%s".formatted(PATH, from, to))
                .expectStatus()
                .isOk()
                .expectBody()
                .returnResult()
                .getResponseBody());
  }
}
