package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.identity.domain.User;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.location.domain.Location;
import dev.manish.dishpatch.location.domain.PostalAddress;
import dev.manish.dishpatch.location.infrastructure.LocationRepository;
import dev.manish.dishpatch.order.OrderFixtures;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The customer list over real HTTP (KAN-318): guests and accounts with one email are one customer,
 * only sales count, managers see their own locations' customers with masked contact details, and
 * only owners export.
 */
class CustomerE2eIT extends ApiE2eTest {

  private static final String PATH = "/api/v1/admin/customers";
  private static final String PHONE = "+12125550187";

  @Autowired private StripeStub.Orders stripeOrders;
  @Autowired private LocationRepository locations;
  @Autowired private TransactionTemplate transactions;
  @Autowired private DataSource dataSource;
  @Autowired private OperatorRepository operators;
  @Autowired private PasswordEncoder passwordEncoder;

  @Test
  void ownerSeesEveryCustomerOnce_findsThem_andOpensOne() {
    Tenant tenant = newTenant();
    UUID location = saveLocation(tenant, "main");
    // No digits: a search also looks for them in phone numbers, and every guest here has the same.
    // The underscore keeps the search for "ana_x." off the other guests' made-up names, like
    // "dana.1".
    String anaEmail = "ana_x.%s@example.com".formatted(TestData.hex(12).replaceAll("\\d", "x"));
    User ana = saveUser(tenant, anaEmail, Role.CUSTOMER);
    // Ana ordered as a guest first and opened an account with the same email later.
    final UUID first = guest(tenant, location, anaEmail, "Ana", 100);
    delivery(tenant, location, ana.getId(), 20);
    UUID refunded = delivery(tenant, location, ana.getId(), 10);
    execute("update orders set refunded_amount = 1.00 where id = :id", refunded);
    UUID cancelled = delivery(tenant, location, ana.getId(), 5);
    execute("update orders set status = 'CANCELLED' where id = :id", cancelled);
    join(tenant, ana.getId(), 120);
    String boEmail = newEmail();
    guest(tenant, location, boEmail, "Bo Long_Name", 0);
    UUID lapsed = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    delivery(tenant, location, lapsed, 70);
    join(tenant, lapsed, 5);
    execute("update loyalty_members set left_at = now() where user_id = :id", lapsed);
    ApiSession owner = signedIn(tenant, Role.OWNER);

    JsonNode page = read(owner, "");

    assertThat(page.get("currency").asString()).isEqualTo("USD");
    assertThat(emails(page)).hasSize(3).startsWith(boEmail, anaEmail);
    JsonNode counts = page.get("counts");
    assertThat(counts.get("all").asInt()).isEqualTo(3);
    assertThat(counts.get("newThisMonth").asInt()).isEqualTo(1);
    assertThat(counts.get("regulars").asInt()).isEqualTo(1);
    assertThat(counts.get("notSeenLately").asInt()).isEqualTo(1);
    assertThat(counts.get("members").asInt()).as("not the one who left").isEqualTo(1);
    JsonNode row = page.get("customers").get(1);
    assertThat(row.get("id").asString()).isEqualTo(first.toString());
    assertThat(row.get("userId").asString()).isEqualTo(ana.getId().toString());
    assertThat(row.get("phone").asString()).isEqualTo(PHONE);
    assertThat(row.get("orders").asInt()).as("the guest order, not the cancelled one").isEqualTo(3);
    assertThat(new BigDecimal(row.get("spent").asString())).isEqualByComparingTo("18.50");
    assertThat(row.get("loyalty").get("points").asInt()).isEqualTo(120);
    JsonNode bo = page.get("customers").get(0);
    assertThat(bo.has("userId")).isFalse();
    assertThat(bo.has("loyalty")).isFalse();

    assertThat(emails(read(owner, "?segment=REGULARS"))).containsExactly(anaEmail);
    assertThat(emails(read(owner, "?segment=NEW_THIS_MONTH"))).containsExactly(boEmail);
    assertThat(emails(read(owner, "?segment=NOT_SEEN_LATELY"))).hasSize(1);
    assertThat(emails(read(owner, "?segment=MEMBERS"))).containsExactly(anaEmail);
    assertThat(emails(read(owner, "?search=long_n"))).containsExactly(boEmail);
    assertThat(emails(read(owner, "?search=longxn"))).as("no wildcard").isEmpty();
    // Without the number in it, which can also be a part of the phone number.
    assertThat(emails(read(owner, "?search=" + anaEmail.substring(0, anaEmail.indexOf('.') + 1))))
        .containsExactly(anaEmail);
    assertThat(emails(read(owner, "?search=555-0187&sort=SPENT")))
        .containsExactly(anaEmail, boEmail);
    assertThat(emails(read(owner, "?sort=ORDERS&size=1"))).containsExactly(anaEmail);
    assertThat(emails(read(owner, "?size=2&page=1"))).hasSize(1);

    JsonNode one = read(owner, "/" + first);
    assertThat(one.get("customer").get("email").asString()).isEqualTo(anaEmail);
    assertThat(new BigDecimal(one.get("averageOrder").asString())).isEqualByComparingTo("6.17");
    assertThat(one.get("address").get("line1").asString()).isEqualTo("5 Elm St");
    assertThat(one.get("favorites").get(0).get("name").asString()).isEqualTo("Cola");
    assertThat(one.get("favorites").get(0).get("ordered").asInt()).isEqualTo(3);
    assertThat(one.get("recentOrders")).hasSize(4);
    assertThat(one.get("recentOrders").get(0).get("status").asString()).isEqualTo("CANCELLED");

    ApiSession stranger = signedIn(newTenant(), Role.OWNER);
    assertThat(emails(read(stranger, ""))).as("another restaurant").isEmpty();
    stranger.get("%s/%s".formatted(PATH, first)).expectStatus().isNotFound();
  }

  @Test
  void managersSeeTheirLocationsMasked_andOnlyOwnersExport() {
    Tenant tenant = newTenant();
    UUID mine = saveLocation(tenant, "mine");
    UUID other = saveLocation(tenant, "other");
    String anaEmail = "ana.%s@example.com".formatted(TestData.hex(8));
    guest(tenant, mine, anaEmail, "=Ana", 3);
    final UUID elsewhere = guest(tenant, other, newEmail(), "Bo", 2);
    guest(tenant, other, anaEmail, "Ana", 1);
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

    JsonNode theirs = read(boss, "");

    assertThat(emails(theirs)).containsExactly("a***@example.com");
    JsonNode ana = theirs.get("customers").get(0);
    assertThat(ana.get("phone").asString()).isEqualTo("***0187");
    assertThat(ana.get("orders").asInt()).as("only at their location").isEqualTo(1);
    assertThat(emails(read(boss, "?search=" + anaEmail))).as("whole email").hasSize(1);
    assertThat(emails(read(boss, "?search=ana."))).as("part of an email").isEmpty();
    assertThat(emails(read(boss, "?search=ana"))).as("part of a name").hasSize(1);
    assertThat(emails(read(boss, "?search=0187"))).as("part of a phone").isEmpty();
    JsonNode opened = read(boss, "/" + ana.get("id").asString());
    assertThat(opened.has("address")).isFalse();
    assertThat(opened.get("recentOrders")).hasSize(1);
    boss.get("%s/%s".formatted(PATH, elsewhere)).expectStatus().isNotFound();
    boss.get("%s?locationId=%s".formatted(PATH, other)).expectStatus().isForbidden();
    boss.get("%s/export".formatted(PATH)).expectStatus().isForbidden();
    signedIn(tenant, Role.STAFF).get(PATH).expectStatus().isForbidden();
    assertThat(exports(tenant)).as("a refused export is not one").isZero();

    byte[] file =
        owner
            .get("%s/export?locationId=%s".formatted(PATH, mine))
            .expectStatus()
            .isOk()
            .expectHeader()
            .contentTypeCompatibleWith("text/csv")
            .expectBody()
            .returnResult()
            .getResponseBody();

    List<String> lines = new String(file, StandardCharsets.UTF_8).lines().toList();
    assertThat(lines).hasSize(2);
    assertThat(lines.get(0))
        .isEqualTo("Name,Email,Phone,Account,Orders,Spent,First order,Last order,Points,Tier");
    assertThat(lines.get(1)).contains("'=Ana").contains(anaEmail).contains(PHONE);
    assertThat(exports(tenant)).isEqualTo(1);
  }

  @Test
  void operator_findsGuestMasked_andOpeningThemIsLogged() {
    Tenant tenant = newTenant();
    UUID location = saveLocation(tenant, "main");
    String anaEmail = "ana.%s@example.com".formatted(TestData.hex(8));
    UUID ana = guest(tenant, location, anaEmail, "Ana", 3);
    ApiSession support = operatorInside(tenant);

    assertThat(emails(read(support, "?search=" + anaEmail))).containsExactly("a***@example.com");
    assertThat(emails(read(support, "?search=ana."))).as("part of an email").isEmpty();
    JsonNode opened = read(support, "/" + ana);
    assertThat(opened.get("customer").get("email").asString()).isEqualTo(anaEmail);
    assertThat(opened.get("address").get("line1").asString()).isEqualTo("5 Elm St");
    support.get("%s/export".formatted(PATH)).expectStatus().isForbidden();
    // The same customer does not exist from inside another restaurant.
    operatorInside(newTenant()).get("%s/%s".formatted(PATH, ana)).expectStatus().isNotFound();

    signedIn(tenant, Role.OWNER)
        .get("/api/v1/audit-events?action=OPERATOR_ACCESS_VIEWED")
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.content.length()")
        .isEqualTo(1)
        .jsonPath("$.content[0].targetId")
        .isEqualTo("GET %s/%s".formatted(PATH, ana));
  }

  private ApiSession operatorInside(Tenant tenant) {
    String email = newEmail();
    operators.saveAndFlush(
        new Operator(
            email, passwordEncoder.encode(PASSWORD), TestData.fullName(), OperatorRole.SUPPORT));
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

  private long exports(Tenant tenant) {
    return JdbcClient.create(dataSource)
        .sql(
            """
            select count(*) from audit_events
             where tenant_id = :tenantId and action = 'CUSTOMERS_EXPORTED'
            """)
        .param("tenantId", tenant.getId())
        .query(Long.class)
        .single();
  }

  private UUID guest(Tenant tenant, UUID location, String email, String name, int daysAgo) {
    UUID customer = saveUser(tenant, newEmail(), Role.CUSTOMER).getId();
    UUID id = delivery(tenant, location, customer, daysAgo);
    JdbcClient.create(dataSource)
        .sql(
            """
            update orders set customer_id = null, guest_name = :name, guest_email = :email,
                              guest_phone = :phone
             where id = :id
            """)
        .param("name", name)
        .param("email", email)
        .param("phone", PHONE)
        .param("id", id)
        .update();
    return id;
  }

  private UUID delivery(Tenant tenant, UUID location, UUID customer, int daysAgo) {
    UUID id =
        stripeOrders.save(
            tenant,
            cola -> OrderFixtures.customerDelivery(location, customer, cola, TestData.hex(8)));
    JdbcClient.create(dataSource)
        .sql("update orders set placed_at = :at where id = :id")
        .param("at", Timestamp.from(Instant.now().minus(Duration.ofDays(daysAgo))))
        .param("id", id)
        .update();
    return id;
  }

  private void execute(String sql, UUID id) {
    JdbcClient.create(dataSource).sql(sql).param("id", id).update();
  }

  private void join(Tenant tenant, UUID user, int points) {
    JdbcClient.create(dataSource)
        .sql(
            """
            insert into loyalty_members (id, tenant_id, user_id, balance, lifetime_points)
            values (:id, :tenantId, :userId, :points, :points)
            """)
        .param("id", UUID.randomUUID())
        .param("tenantId", tenant.getId())
        .param("userId", user)
        .param("points", points)
        .update();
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
                            ZoneId.of("America/New_York"),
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

  private static List<String> emails(JsonNode page) {
    List<String> emails = new ArrayList<>();
    page.get("customers").forEach(customer -> emails.add(customer.get("email").asString()));
    return emails;
  }

  private static JsonNode read(ApiSession session, String query) {
    return JsonMapper.shared()
        .readTree(
            session
                .get(PATH + query)
                .expectStatus()
                .isOk()
                .expectBody()
                .returnResult()
                .getResponseBody());
  }
}
