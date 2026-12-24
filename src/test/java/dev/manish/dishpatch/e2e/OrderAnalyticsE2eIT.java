package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.order.domain.NewOrder;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Function;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Daily order analytics over real HTTP (KAN-212): each location's days in its own time zone,
 * cancelled orders and refunds apart from sales, owners across locations and managers kept to
 * theirs (BR-007).
 */
class OrderAnalyticsE2eIT extends ApiE2eTest {

  private static final String PATH = "/api/v1/orders/analytics";

  @Autowired private StripeStub.Orders stripeOrders;
  @Autowired private LocationRepository locations;
  @Autowired private TransactionTemplate transactions;
  @Autowired private DataSource dataSource;

  @Test
  void ownerSeesEachLocationsLocalDays_andManagersOnlyTheirs() {
    Tenant tenant = newTenant();
    UUID east = saveLocation(tenant, "east", "America/New_York");
    UUID west = saveLocation(tenant, "west", "America/Los_Angeles");
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    // 03:30 UTC on March 15 is still March 14 in New York; 05:00 UTC is March 14 in Los Angeles.
    final UUID late = order(tenant, east, customer, "E-1", "2027-03-15T03:30:00Z");
    final UUID cancelled = order(tenant, east, customer, "E-2", "2027-03-15T15:00:00Z");
    order(tenant, west, customer, "W-1", "2027-03-15T05:00:00Z");
    order(tenant, west, customer, "W-2", "2027-03-16T09:00:00Z");
    JdbcClient jdbc = JdbcClient.create(dataSource);
    jdbc.sql("update orders set refunded_amount = 1.00 where id = :id").param("id", late).update();
    jdbc.sql("update orders set status = 'CANCELLED' where id = :id")
        .param("id", cancelled)
        .update();
    ApiSession owner = signedIn(tenant, Role.OWNER);

    JsonNode days = read(owner, range("2027-03-14", "2027-03-15")).get("days");

    List<String> rows = new ArrayList<>();
    days.forEach(day ->
        rows.add(
            "%s %s orders=%d cancelled=%d refunded=%s"
                .formatted(
                    day.get("date").asString(),
                    day.get("locationId").asString().equals(east.toString()) ? "east" : "west",
                    day.get("orders").asInt(),
                    day.get("cancelledOrders").asInt(),
                    new BigDecimal(day.get("refunded").asString())
                        .stripTrailingZeros()
                        .toPlainString())));
    assertThat(rows)
        .containsExactlyInAnyOrder(
            "2027-03-14 east orders=1 cancelled=0 refunded=1",
            "2027-03-14 west orders=1 cancelled=0 refunded=0",
            "2027-03-15 east orders=0 cancelled=1 refunded=0");
    assertThat(days.get(0).get("date").asString()).isEqualTo("2027-03-14");
    days.forEach(day -> {
      assertThat(day.get("sales").isString()).as("sales is a JSON string").isTrue();
      assertThat(day.get("cancelledAmount").isString()).as("cancelledAmount").isTrue();
      assertThat(day.get("refunded").isString()).as("refunded is a JSON string").isTrue();
    });
    assertThat(new BigDecimal(days.get(0).get("sales").asString())).isPositive();
    // One cola, without the delivery fee.
    assertThat(new BigDecimal(days.get(0).get("foodSales").asString()))
        .isEqualByComparingTo("2.50");
    assertThat(days.get(0).get("currency").asString()).isEqualTo("USD");

    String managerEmail = newEmail();
    UUID manager = saveUser(tenant, managerEmail, Role.MANAGER).getId();
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/locations/%s/staff/%s".formatted(west, manager),
            null,
            headers -> {})
        .expectStatus()
        .is2xxSuccessful();
    ApiSession boss = browser(tenant);
    boss.signIn(managerEmail, PASSWORD);
    JsonNode theirs = read(boss, range("2027-03-14", "2027-03-16")).get("days");
    assertThat(theirs).hasSize(2);
    theirs.forEach(day -> assertThat(day.get("locationId").asString()).isEqualTo(west.toString()));
    boss.get("%s?from=2027-03-14&to=2027-03-15&locationId=%s".formatted(PATH, east))
        .expectStatus()
        .isForbidden()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("LOCATION_NOT_ASSIGNED");

    owner
        .get(range("2027-03-15", "2027-03-14"))
        .expectStatus()
        .isBadRequest()
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("REPORT_RANGE_INVALID");
    signedIn(tenant, Role.STAFF).get(PATH).expectStatus().isForbidden();
    read(signedIn(newTenant(), Role.OWNER), range("2027-03-14", "2027-03-15"))
        .get("days")
        .forEach(day ->
            assertThat(day.get("locationId").asString()).isNotIn(east.toString(), west.toString()));
  }

  @Test
  void cardOrdersCountOnlyOncePaid_whileCashOrdersCountAtOnce() {
    Tenant tenant = newTenant();
    UUID location = saveLocation(tenant, "main", "America/New_York");
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    UUID cash = order(tenant, location, customer, "M-1", "2027-03-20T16:00:00Z");
    UUID unpaid =
        order(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "M-2"),
            "2027-03-20T17:00:00Z");
    UUID paid =
        order(
            tenant,
            cola -> OrderFixtures.customerPickupPaidOnline(location, customer, cola, "M-3"),
            "2027-03-20T18:00:00Z");
    stripeOrders.paid(tenant, paid, "pi_%s".formatted(TestData.hex(24)));
    JdbcClient jdbc = JdbcClient.create(dataSource);
    BigDecimal expected =
        jdbc.sql("select sum(total) from orders where id in (:ids)")
            .param("ids", List.of(cash, paid))
            .query(BigDecimal.class)
            .single();

    JsonNode days =
        read(signedIn(tenant, Role.OWNER), range("2027-03-20", "2027-03-20")).get("days");

    int orders = 0;
    BigDecimal sales = BigDecimal.ZERO;
    for (JsonNode day : days) {
      orders += day.get("orders").asInt();
      sales = sales.add(new BigDecimal(day.get("sales").asString()));
    }
    assertThat(orders).as("the cash order and the paid card order, not %s", unpaid).isEqualTo(2);
    assertThat(sales).isEqualByComparingTo(expected);
  }

  private UUID order(Tenant tenant, Function<UUID, NewOrder> order, String at) {
    UUID id = stripeOrders.save(tenant, order);
    JdbcClient.create(dataSource)
        .sql("update orders set placed_at = :at where id = :id")
        .param("at", Timestamp.from(Instant.parse(at)))
        .param("id", id)
        .update();
    return id;
  }

  private UUID order(Tenant tenant, UUID location, UUID customer, String number, String at) {
    UUID id =
        stripeOrders.save(
            tenant, cola -> OrderFixtures.customerDelivery(location, customer, cola, number));
    JdbcClient.create(dataSource)
        .sql("update orders set placed_at = :at where id = :id")
        .param("at", Timestamp.from(Instant.parse(at)))
        .param("id", id)
        .update();
    return id;
  }

  private UUID saveLocation(Tenant tenant, String slug, String zone) {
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
                            ZoneId.of(zone),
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

  private static String range(String from, String to) {
    return "%s?from=%s&to=%s".formatted(PATH, from, to);
  }

  private static JsonNode read(ApiSession session, String path) {
    return JsonMapper.shared()
        .readTree(
            session.get(path).expectStatus().isOk().expectBody().returnResult().getResponseBody());
  }
}
