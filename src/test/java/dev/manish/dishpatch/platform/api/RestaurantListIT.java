package dev.manish.dishpatch.platform.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.platform.application.RestaurantOverview;
import dev.manish.dishpatch.platform.domain.RestaurantFilter;
import dev.manish.dishpatch.platform.domain.WaitingRestaurant;
import dev.manish.dishpatch.platform.domain.WaitingRestaurant.Reason;
import dev.manish.dishpatch.platform.domain.WaitingRestaurant.ReasonKind;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestLocations;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import net.ttddyy.dsproxy.ExecutionInfo;
import net.ttddyy.dsproxy.QueryInfo;
import net.ttddyy.dsproxy.listener.ChainListener;
import net.ttddyy.dsproxy.listener.QueryExecutionListener;
import net.ttddyy.dsproxy.support.ProxyDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** The console's restaurant lists: plan, domain, payouts, orders and who waits (KAN-320). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class RestaurantListIT {

  private static final String TENANTS = PlatformTenantController.PATH;

  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;
  @Autowired private SchemaOwner schemaOwner;
  @Autowired private RestaurantOverview overview;
  @Autowired private Clock clock;

  private JdbcClient jdbc;
  private String marker;
  private UUID tenant;
  private UUID uptown;
  private UUID downtown;

  /** One restaurant with two open locations, two years old so that it has waited the longest. */
  @BeforeEach
  void openRestaurant() {
    jdbc = JdbcClient.create(dataSource);
    marker = TestData.hex(12);
    tenant = tenant("Diner %s".formatted(marker), "r-%s".formatted(marker));
    uptown = TestLocations.insert(jdbc, tenant);
    downtown = TestLocations.insert(jdbc, tenant);
  }

  @Test
  void row_showsOnePlanPayoutsAndOrders_whenEveryLocationHasThem() throws Exception {
    UUID plan = plan("Growth");
    subscribe(uptown, plan);
    subscribe(downtown, plan);
    account(uptown, true, false);
    account(downtown, true, false);
    domain("a-%s.example.com".formatted(marker), false);
    domain("b-%s.example.com".formatted(marker), true);
    order(uptown, "PICKED_UP", "PAID", Duration.ofDays(1));
    order(downtown, "PENDING", "PAID", Duration.ofDays(29));
    // None of these count: too old, cancelled, and never paid.
    order(uptown, "PICKED_UP", "PAID", Duration.ofDays(31));
    order(uptown, "CANCELLED", "PAID", Duration.ofDays(1));
    order(uptown, "PENDING", "PENDING", Duration.ofDays(1));

    list("q", marker)
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.page.totalElements").value(1))
        .andExpect(jsonPath("$.content[0].locations").value(2))
        .andExpect(jsonPath("$.content[0].plans[*].name").value(contains("Growth")))
        .andExpect(jsonPath("$.content[0].mixedPlans").value(false))
        .andExpect(jsonPath("$.content[0].payoutsEnabled").value(true))
        .andExpect(jsonPath("$.content[0].ordersLast30Days").value(2))
        // The verified domain speaks for the restaurant, though the other one is older.
        .andExpect(jsonPath("$.content[0].domain.name").value("b-%s.example.com".formatted(marker)))
        .andExpect(jsonPath("$.content[0].domain.verified").value(true));
  }

  @Test
  void restaurantWithTwoPlans_saysSo_andIsFoundByEither() throws Exception {
    UUID basic = plan("Basic");
    UUID growth = plan("Growth");
    subscribe(uptown, growth);
    list("q", marker)
        .andExpect(jsonPath("$.content[0].mixedPlans").value(true))
        .andExpect(jsonPath("$.content[0].plans[*].name").value(contains("Growth")));
    subscribe(downtown, basic);

    list("planId", basic.toString())
        .andExpect(jsonPath("$.content.length()").value(1))
        .andExpect(jsonPath("$.content[0].id").value(tenant.toString()))
        .andExpect(jsonPath("$.content[0].plans[*].name").value(contains("Basic", "Growth")))
        .andExpect(jsonPath("$.content[0].mixedPlans").value(true));
    list("planId", growth.toString()).andExpect(jsonPath("$.content.length()").value(1));
    list("planId", UUID.randomUUID().toString()).andExpect(jsonPath("$.content.length()").value(0));
  }

  @Test
  void payouts_areOnOnlyWhenEveryOpenLocationHasThem() throws Exception {
    account(uptown, true, false);
    payoutsAre(false);

    account(downtown, true, true);
    payoutsAre(false);

    TestLocations.archive(jdbc, downtown);
    payoutsAre(true);
  }

  @Test
  void search_findsDomains_andNewRestaurantShowsNothingYet() throws Exception {
    domain("menu-%s.example.com".formatted(marker), false);
    tenant("Empty %s".formatted(marker), "e-%s".formatted(marker));

    list("q", "MENU-%s".formatted(marker))
        .andExpect(jsonPath("$.content.length()").value(1))
        .andExpect(jsonPath("$.content[0].id").value(tenant.toString()))
        .andExpect(jsonPath("$.content[0].domain.verified").value(false));
    list("q", "Empty %s".formatted(marker))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.content[0].locations").value(0))
        .andExpect(jsonPath("$.content[0].plans").isEmpty())
        .andExpect(jsonPath("$.content[0].mixedPlans").value(false))
        .andExpect(jsonPath("$.content[0].payoutsEnabled").value(false))
        .andExpect(jsonPath("$.content[0].domain").doesNotExist());
  }

  @Test
  void waiting_givesEachReasonWithItsDate_longestWaitFirst() throws Exception {
    account(uptown, true, false);
    account(downtown, false, false);
    String host = "wait-%s.example.com".formatted(marker);
    domain(host, false);
    Instant longAgo =
        clock
            .instant()
            .minus(Duration.ofDays(9000))
            .truncatedTo(ChronoUnit.SECONDS)
            .plusMillis(125);
    schemaOwner
        .jdbc()
        .sql("update tenant_domains set created_at = :at where domain = :host")
        .param("at", longAgo.atOffset(ZoneOffset.UTC))
        .param("host", host)
        .update();

    mvc.perform(asOperator(get("%s/waiting".formatted(TENANTS))))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.content[0].id").value(tenant.toString()))
        .andExpect(jsonPath("$.content[0].waitingSince").value(longAgo.toString()))
        .andExpect(
            jsonPath("$.content[0].reasons[*].reason")
                .value(contains("DOMAIN_NOT_VERIFIED", "BANK_DETAILS_MISSING")))
        .andExpect(jsonPath("$.content[0].reasons[*].subject").value(contains(host, "Downtown")));

    // Suspended, it no longer waits for anyone.
    jdbc.sql("update tenants set status = 'SUSPENDED' where id = :id").param("id", tenant).update();
    assertThat(waitingIds()).doesNotContain(tenant);
  }

  @Test
  void restaurantWithEverythingInPlace_doesNotWait() {
    account(uptown, true, false);
    assertThat(reasons()).extracting(Reason::kind).containsExactly(ReasonKind.BANK_DETAILS_MISSING);

    account(downtown, true, false);
    domain("ok-%s.example.com".formatted(marker), true);

    assertThat(waitingIds()).doesNotContain(tenant);
  }

  /** Each open design request is a reason of its own, until an operator marks it done. */
  @Test
  void openDesignRequest_waitsForAnOperator_untilItIsDone() throws Exception {
    account(uptown, true, false);
    account(downtown, true, false);
    String owner = TestData.fullName();
    Instant sent = clock.instant().minus(Duration.ofDays(3)).truncatedTo(ChronoUnit.SECONDS);
    UUID request = designRequest(owner, sent);

    assertThat(reasons()).containsExactly(new Reason(ReasonKind.DESIGN_REQUEST_OPEN, sent, owner));

    String done = "%s/%s/design-requests/%s/done".formatted(TENANTS, tenant, request);
    mvc.perform(asOperator(post(done)).with(csrf())).andExpect(status().isOk());
    assertThat(waitingIds()).doesNotContain(tenant);
  }

  /** One that disconnected its bank waits since then, not since it first connected. */
  @Test
  void restaurantThatDisconnectedItsBank_waitsSinceThatDay() {
    account(uptown, true, false);
    account(downtown, true, true);
    jdbc.sql("update payment_accounts set created_at = :at where location_id = :location")
        .param("at", clock.instant().minus(Duration.ofDays(400)).atOffset(ZoneOffset.UTC))
        .param("location", downtown)
        .update();

    assertThat(reasons())
        .singleElement()
        .satisfies(reason ->
            assertThat(reason.since()).isAfter(clock.instant().minus(Duration.ofDays(1))));
  }

  /** A page costs the same number of statements for one restaurant and for many. */
  @Test
  void page_takesTheSameNumberOfQueries_whateverItsSize() {
    UUID plan = plan("Counted");
    subscribe(uptown, plan);
    int one = statements(() -> page(1));
    for (int i = 0; i < 5; i++) {
      UUID more = tenant("Diner %s %d".formatted(marker, i), "m%d-%s".formatted(i, marker));
      subscribe(more, TestLocations.insert(jdbc, more), plan);
    }

    assertThat(page(50).getContent()).hasSize(6);
    assertThat(statements(() -> page(50))).isEqualTo(one).isLessThanOrEqualTo(4);
    assertThat(statements(() -> overview.waiting(PageRequest.of(0, 50))))
        .isEqualTo(statements(() -> overview.waiting(PageRequest.of(0, 1))));
  }

  @Test
  void locationsList_showsEachLocationsPayoutsAndOrders() throws Exception {
    account(uptown, true, false);
    order(uptown, "PICKED_UP", "PAID", Duration.ofDays(2));

    String row = "$.content[?(@.id == '%s')].%s";
    mvc.perform(asOperator(get("%s/%s/locations".formatted(TENANTS, tenant))))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.content.length()").value(2))
        .andExpect(jsonPath(row.formatted(uptown, "payoutsEnabled")).value(true))
        .andExpect(jsonPath(row.formatted(uptown, "ordersLast30Days")).value(1))
        .andExpect(jsonPath(row.formatted(uptown, "name")).value("Downtown"))
        .andExpect(jsonPath(row.formatted(downtown, "payoutsEnabled")).value(false))
        .andExpect(jsonPath(row.formatted(downtown, "ordersLast30Days")).value(0));
  }

  private void payoutsAre(boolean on) throws Exception {
    list("q", marker).andExpect(jsonPath("$.content[0].payoutsEnabled").value(on));
  }

  private Page<?> page(int size) {
    return overview.list(
        new RestaurantFilter(null, marker, null), PageRequest.of(0, size, Sort.by("name", "id")));
  }

  private List<UUID> waitingIds() {
    return waiting().stream().map(WaitingRestaurant::id).toList();
  }

  private List<Reason> reasons() {
    return waiting().stream()
        .filter(restaurant -> restaurant.id().equals(tenant))
        .flatMap(restaurant -> restaurant.reasons().stream())
        .toList();
  }

  // Other test classes leave restaurants behind, so the page takes all of them.
  private List<WaitingRestaurant> waiting() {
    return overview.waiting(PageRequest.of(0, 100_000)).getContent();
  }

  private ResultActions list(String param, String value) throws Exception {
    return mvc.perform(asOperator(get(TENANTS).param(param, value)));
  }

  private MockHttpServletRequestBuilder asOperator(MockHttpServletRequestBuilder request) {
    String token =
        tokens
            .issueForOperator(UUID.randomUUID(), OperatorRole.SUPPORT.tokenRoles(), clock.instant())
            .value();
    return request.header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token));
  }

  private UUID tenant(String name, String slug) {
    UUID id = UUID.randomUUID();
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(id, slug, name)
        .update();
    return id;
  }

  private UUID plan(String name) {
    UUID id = UUID.randomUUID();
    jdbc.sql(
            """
            insert into plans (id, code, name, price, currency, trial_days, active)
            values (?, ?, ?, 10, 'USD', 0, true)
            """)
        .params(id, "p-%s".formatted(TestData.hex(12)), name)
        .update();
    return id;
  }

  private void subscribe(UUID location, UUID plan) {
    subscribe(tenant, location, plan);
  }

  private void subscribe(UUID owner, UUID location, UUID plan) {
    jdbc.sql(
            """
            insert into location_subscriptions (id, tenant_id, location_id, plan_id, status)
            values (?, ?, ?, ?, 'ACTIVE')
            """)
        .params(UUID.randomUUID(), owner, location, plan)
        .update();
  }

  private void account(UUID location, boolean payouts, boolean disconnected) {
    jdbc.sql(
            """
            insert into payment_accounts (id, tenant_id, location_id, provider, external_id,
                                          payouts_enabled, disconnected_at)
            values (:id, :tenant, :location, 'STRIPE', :external, :payouts,
                    case when :disconnected then now() end)
            """)
        .param("id", UUID.randomUUID())
        .param("tenant", tenant)
        .param("location", location)
        .param("external", "acct_%s".formatted(TestData.hex(16)))
        .param("payouts", payouts)
        .param("disconnected", disconnected)
        .update();
  }

  private UUID designRequest(String owner, Instant sent) {
    UUID id = UUID.randomUUID();
    jdbc.sql(
            """
            insert into design_requests (id, tenant_id, note, sent_by, created_at)
            values (?, ?, 'A warmer color', ?, ?)
            """)
        .params(id, tenant, owner, sent.atOffset(ZoneOffset.UTC))
        .update();
    return id;
  }

  private void domain(String host, boolean verified) {
    jdbc.sql(
            """
            insert into tenant_domains (id, tenant_id, domain, verification_token, verified_at)
            values (:id, :tenant, :host, :token, case when :verified then now() end)
            """)
        .param("id", UUID.randomUUID())
        .param("tenant", tenant)
        .param("host", host)
        .param("token", TestData.hex(32))
        .param("verified", verified)
        .update();
  }

  private void order(UUID location, String status, String payment, Duration ago) {
    jdbc.sql(
            """
            insert into orders (id, tenant_id, location_id, order_number, guest_name, guest_email,
                                guest_phone, fulfillment, payment_method, payment_status, status,
                                currency, tax_rate, subtotal, tax, total, placed_at)
            values (:id, :tenant, :location, :number, :name, :email, '+15555550100', 'PICKUP',
                    'ONLINE', :payment, :status, 'USD', 0, :amount, 0, :amount, :placedAt)
            """)
        .param("id", UUID.randomUUID())
        .param("tenant", tenant)
        .param("location", location)
        .param("number", TestData.hex(12))
        .param("name", TestData.fullName())
        .param("email", TestData.email())
        .param("payment", payment)
        .param("status", status)
        .param("amount", BigDecimal.TEN)
        .param("placedAt", clock.instant().minus(ago).atOffset(ZoneOffset.UTC))
        .update();
  }

  /** Counts the statements this thread sends, all of which go through the data source proxy. */
  private int statements(Runnable work) {
    Thread counting = Thread.currentThread();
    AtomicInteger count = new AtomicInteger();
    QueryExecutionListener counter =
        new QueryExecutionListener() {
          @Override
          public void beforeQuery(ExecutionInfo execution, List<QueryInfo> queries) {
            // Counted once the statement has run.
          }

          @Override
          public void afterQuery(ExecutionInfo execution, List<QueryInfo> queries) {
            if (Thread.currentThread().equals(counting)) {
              count.incrementAndGet();
            }
          }
        };
    List<QueryExecutionListener> listeners =
        ((ChainListener) ((ProxyDataSource) dataSource).getProxyConfig().getQueryListener())
            .getListeners();
    listeners.add(counter);
    try {
      work.run();
    } finally {
      listeners.remove(counter);
    }
    return count.get();
  }
}
