package dev.manish.dishpatch.printing.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.hivemq.client.mqtt.MqttClient;
import com.hivemq.client.mqtt.mqtt3.Mqtt3BlockingClient;
import com.hivemq.client.mqtt.mqtt3.exceptions.Mqtt3ConnAckException;
import dev.manish.dishpatch.printing.application.PrinterLoginCleanup;
import dev.manish.dishpatch.printing.infrastructure.BrokerAccounts;
import dev.manish.dishpatch.printing.infrastructure.MosquittoContainer;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A new printer gets its first broker login from an operator, its owner gives it new ones once it
 * is claimed, and removing the printer takes its login back, with the broker running throughout
 * (KAN-293). Each test uses its own tenants and CPU ids.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
@Testcontainers
class PrinterBrokerLoginIT {

  @Container static final MosquittoContainer BROKER = new MosquittoContainer();

  private static final String PRINTER = "/api/v1/locations/{locationId}/printers/{printerId}";

  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;
  @Autowired private PrinterLoginCleanup cleanup;
  @Autowired private BrokerAccounts brokerAccounts;
  @Autowired private PasswordEncoder passwordEncoder;

  private JdbcClient jdbc;

  /** A tenant with one location. */
  private record Tenant(UUID id, String slug, UUID locationId) {}

  @DynamicPropertySource
  static void printing(DynamicPropertyRegistry registry) {
    registry.add("dishpatch.printing.enabled", () -> "true");
    registry.add("dishpatch.printing.host", BROKER::getHost);
    registry.add("dishpatch.printing.port", () -> BROKER.getMappedPort(1883));
    registry.add("dishpatch.printing.tls", () -> "false");
    registry.add("dishpatch.printing.username", () -> MosquittoContainer.WORKER);
    registry.add("dishpatch.printing.password", () -> MosquittoContainer.WORKER_PASSWORD);
  }

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
  }

  @Test
  void claimedPrinter_getsLogin_andNewOneSignsTheOldOneOut() throws Exception {
    Tenant tenant = newTenant();
    String cpuId = newCpuId();
    String printerId = claimed(tenant, cpuId);

    JsonNode first =
        read(
            issue(tenant, printerId)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.host").value(BROKER.getHost()))
                .andExpect(jsonPath("$.port").value(BROKER.getMappedPort(1883)))
                .andExpect(jsonPath("$.tls").value(false))
                .andExpect(jsonPath("$.username").value(cpuId))
                .andExpect(matchesContract()));
    Mqtt3BlockingClient printer = connect(cpuId, first.get("password").asString());

    JsonNode second = read(issue(tenant, printerId).andExpect(status().isOk()));

    assertThat(second.get("password").asString()).isNotEqualTo(first.get("password").asString());
    Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> !printer.getState().isConnected());
    assertRefused(cpuId, first.get("password").asString());
    connect(cpuId, second.get("password").asString()).disconnect();
  }

  @Test
  void unclaimedPrinter_firstLoginComesFromAnOperator_thenTheOwnerReplacesIt() throws Exception {
    Tenant tenant = newTenant();
    String cpuId = newCpuId();
    String printerId = added(tenant, cpuId);

    issue(tenant, printerId)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PRINTER_NOT_CLAIMED"))
        .andExpect(matchesContract());
    assertThat(accountNames()).doesNotContain(cpuId);

    JsonNode first =
        read(
            issueFirst(cpuId)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.username").value(cpuId))
                .andExpect(matchesContract()));
    Mqtt3BlockingClient printer = connect(cpuId, first.get("password").asString());

    markClaimed(printerId);
    String own =
        read(issue(tenant, printerId).andExpect(status().isOk())).get("password").asString();

    Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> !printer.getState().isConnected());
    assertRefused(cpuId, first.get("password").asString());
    connect(cpuId, own).disconnect();
  }

  /** The claim is not committed yet when the operator asks, so a plain read still misses it. */
  @Test
  void operator_whileTheOwnerClaimsThePrinter_waitsAndIsRefused() throws Exception {
    String cpuId = newCpuId();
    UUID printerId = UUID.fromString(added(newTenant(), cpuId));
    String password = read(issueFirst(cpuId).andExpect(status().isOk())).get("password").asString();
    final Mqtt3BlockingClient signedIn = connect(cpuId, password);

    CompletableFuture<ResultActions> asked =
        new TransactionTemplate(new DataSourceTransactionManager(dataSource))
            .execute(claiming -> {
              jdbc.sql("update printers set claimed_at = now() where id = ?")
                  .param(printerId)
                  .update();
              CompletableFuture<ResultActions> asking =
                  CompletableFuture.supplyAsync(() -> issueFirstUnchecked(cpuId));
              Awaitility.await()
                  .atMost(Duration.ofSeconds(4))
                  .until(() -> asking.isDone() || waitsForTheClaim());
              return asking;
            });

    asked
        .get(10, TimeUnit.SECONDS)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PRINTER_ALREADY_CLAIMED"));
    assertThat(signedIn.getState().isConnected()).isTrue();
    signedIn.disconnect();
  }

  @Test
  void operator_firstLogin_endsTheCodePrintedBeforeIt_soNoClaimIsLeftSignedOut() throws Exception {
    Tenant tenant = newTenant();
    String cpuId = newCpuId();
    String printerId = added(tenant, cpuId);
    printedCode(printerId, "48201937");

    issueFirst(cpuId).andExpect(status().isOk());

    claim(tenant, printerId, "48201937")
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("PRINTER_CLAIM_CODE_REJECTED"));
    printedCode(printerId, "11112222");
    claim(tenant, printerId, "11112222").andExpect(status().isOk());
  }

  @Test
  void operator_refusedForClaimedPrinter_leavesAnotherRestaurantsCodeAlone() throws Exception {
    String cpuId = newCpuId();
    claimed(newTenant(), cpuId);
    String waiting = added(newTenant(), cpuId);
    printedCode(waiting, "48201937");

    issueFirst(cpuId).andExpect(status().isConflict());

    assertThat(
            jdbc.sql("select claim_code_hash is not null from printers where id = ?")
                .param(UUID.fromString(waiting))
                .query(Boolean.class)
                .single())
        .isTrue();
  }

  @Test
  void operator_cpuIdNoRestaurantAdded_getsNoLogin() throws Exception {
    String cpuId = newCpuId();

    issueFirst(cpuId).andExpect(status().isNotFound()).andExpect(matchesContract());

    assertThat(accountNames()).doesNotContain(cpuId);
  }

  @Test
  void claimedPrinter_getsNoFirstLogin_andKeepsTheOneItHas() throws Exception {
    Tenant owner = newTenant();
    String cpuId = newCpuId();
    String password = read(issue(owner, claimed(owner, cpuId))).get("password").asString();

    issueFirst(cpuId)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PRINTER_ALREADY_CLAIMED"))
        .andExpect(matchesContract());

    connect(cpuId, password).disconnect();
  }

  @Test
  void anotherRestaurantsUnclaimedRow_cannotSignTheClaimedPrinterOut() throws Exception {
    Tenant owner = newTenant();
    Tenant other = newTenant();
    String cpuId = newCpuId();
    String password = read(issue(owner, claimed(owner, cpuId))).get("password").asString();

    issue(other, added(other, cpuId)).andExpect(status().isConflict());

    connect(cpuId, password).disconnect();
  }

  @Test
  void printerWithPasswordFileAccount_anotherRestaurantsRow_getsNoSecondLogin() throws Exception {
    Tenant other = newTenant();
    // MosquittoContainer.PRINTER signs in with an MQTT_PRINTER_ACCOUNTS account, which the plugin
    // doesn't list. Its fixed CPU id may already be claimed in a shared test database, so this
    // restaurant only adds it: an unclaimed row gets no login beside the password-file one.
    issue(other, added(other, MosquittoContainer.PRINTER))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PRINTER_NOT_CLAIMED"));

    assertThat(accountNames()).doesNotContain(MosquittoContainer.PRINTER);
  }

  @Test
  void removedPrinter_losesItsLogin_unlessAnotherRestaurantStillHasIt() throws Exception {
    Tenant owner = newTenant();
    Tenant other = newTenant();
    String kept = newCpuId();
    String removed = newCpuId();
    String keptId = claimed(owner, kept);
    String removedId = claimed(owner, removed);
    final String keptPassword = read(issue(owner, keptId)).get("password").asString();
    String removedPassword = read(issue(owner, removedId)).get("password").asString();
    added(other, kept);
    final Mqtt3BlockingClient signedIn = connect(removed, removedPassword);

    mvc.perform(as(owner, "MANAGER", delete(PRINTER, owner.locationId(), removedId)))
        .andExpect(status().isNoContent());
    mvc.perform(as(owner, "MANAGER", delete(PRINTER, owner.locationId(), keptId)))
        .andExpect(status().isNoContent());
    cleanup.removeUnused();

    Awaitility.await()
        .atMost(Duration.ofSeconds(5))
        .until(() -> !signedIn.getState().isConnected());
    assertRefused(removed, removedPassword);
    connect(kept, keptPassword).disconnect();
  }

  @Test
  void locationWithItsOwnBroker_getsNoPlatformLogin_andLosesTheOneItHad() throws Exception {
    Tenant tenant = newTenant();
    String cpuId = newCpuId();
    String printerId = claimed(tenant, cpuId);
    String password =
        read(issue(tenant, printerId).andExpect(status().isOk())).get("password").asString();
    final Mqtt3BlockingClient signedIn = connect(cpuId, password);

    useOwnBroker(tenant);

    issue(tenant, printerId)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PRINTER_USES_OWN_BROKER"))
        .andExpect(matchesContract());
    issueFirst(cpuId).andExpect(status().isNotFound());
    cleanup.removeUnused();
    Awaitility.await()
        .atMost(Duration.ofSeconds(5))
        .until(() -> !signedIn.getState().isConnected());
    assertRefused(cpuId, password);
  }

  @Test
  void locationBackOnThePlatformsBroker_getsNoLoginUntilItClaimsAgain() throws Exception {
    Tenant owner = newTenant();
    Tenant other = newTenant();
    String cpuId = newCpuId();
    added(owner, cpuId);
    String password = read(issueFirst(cpuId).andExpect(status().isOk())).get("password").asString();
    final Mqtt3BlockingClient signedIn = connect(cpuId, password);
    useOwnBroker(other);
    final String othersPrinter = claimed(other, cpuId);

    mvc.perform(
            as(
                other,
                "OWNER",
                delete("/api/v1/admin/locations/{locationId}/printer-broker", other.locationId())))
        .andExpect(status().isNoContent());

    issue(other, othersPrinter)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PRINTER_NOT_CLAIMED"))
        .andExpect(matchesContract());
    assertThat(signedIn.getState().isConnected()).isTrue();
    connect(cpuId, password).disconnect();
  }

  /** Marks the tenant's location as printing through a broker of its own (KAN-210). */
  private void useOwnBroker(Tenant tenant) {
    jdbc.sql(
            """
            insert into location_brokers (id, tenant_id, location_id, host, port, tls, username,
              password_encrypted, reply_topic, heartbeat_topic)
            values (?, ?, ?, 'broker.invalid', 8883, true, 'platform', 'not-used', 'PrintSuccess',
              'heartbeat')
            """)
        .params(UUID.randomUUID(), tenant.id(), tenant.locationId())
        .update();
  }

  private Set<String> accountNames() {
    return brokerAccounts.names();
  }

  private ResultActions issue(Tenant tenant, String printerId) throws Exception {
    return mvc.perform(
        as(tenant, "MANAGER", post(PRINTER + "/broker-login", tenant.locationId(), printerId)));
  }

  private ResultActions issueFirst(String cpuId) throws Exception {
    String token =
        tokens.issueForOperator(UUID.randomUUID(), List.of("OPERATOR", "OPERATOR_ADMIN")).value();
    return mvc.perform(
        post("/api/v1/platform/printers/{cpuId}/broker-login", cpuId)
            .with(csrf())
            .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token)));
  }

  /** For a thread of its own, whose work can't throw checked exceptions. */
  private ResultActions issueFirstUnchecked(String cpuId) {
    try {
      return issueFirst(cpuId);
    } catch (Exception e) {
      throw new CompletionException(e);
    }
  }

  /** Whether another connection waits for a printer row that is locked. */
  private boolean waitsForTheClaim() {
    return jdbc.sql(
            """
            select exists(select 1 from pg_stat_activity
              where wait_event_type = 'Lock' and query ilike '%printers%')
            """)
        .query(Boolean.class)
        .single();
  }

  /** Stands in for the page the printer prints. */
  private void printedCode(String printerId, String code) {
    jdbc.sql(
            """
            update printers set claim_code_hash = :hash,
              claim_code_expires_at = now() + interval '15 minutes', claim_attempts = 0
             where id = :id
            """)
        .param("hash", passwordEncoder.encode(code))
        .param("id", UUID.fromString(printerId))
        .update();
  }

  private ResultActions claim(Tenant tenant, String printerId, String code) throws Exception {
    return mvc.perform(
        as(
            tenant,
            "MANAGER",
            post(PRINTER + "/claim", tenant.locationId(), printerId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\": \"%s\"}".formatted(code))));
  }

  private static JsonNode read(ResultActions result) throws Exception {
    return JsonMapper.shared().readTree(result.andReturn().getResponse().getContentAsString());
  }

  private Tenant newTenant() {
    UUID id = UUID.randomUUID();
    String slug = "printer-logins-" + id;
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(id, slug, slug)
        .update();
    return new Tenant(id, slug, TestLocations.insert(jdbc, id));
  }

  private static String newCpuId() {
    return UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase();
  }

  private String added(Tenant tenant, String cpuId) throws Exception {
    String body =
        mvc.perform(
                as(
                    tenant,
                    "OWNER",
                    post("/api/v1/locations/{locationId}/printers", tenant.locationId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                            "{\"cpuId\": \"%s\", \"name\": \"Kitchen\", \"role\": \"KITCHEN\"}"
                                .formatted(cpuId))))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonMapper.shared().readTree(body).get("id").asString();
  }

  /** Adds a printer and marks it claimed, as typing in its printed code would. */
  private String claimed(Tenant tenant, String cpuId) throws Exception {
    String id = added(tenant, cpuId);
    markClaimed(id);
    return id;
  }

  private void markClaimed(String printerId) {
    jdbc.sql(
            """
            update printers
               set claimed_at = now(),
                   claim_broker_id = (select b.id from location_brokers b
                                       where b.location_id = printers.location_id)
             where id = :id
            """)
        .param("id", UUID.fromString(printerId))
        .update();
  }

  private MockHttpServletRequestBuilder as(
      Tenant tenant, String role, MockHttpServletRequestBuilder request) {
    UUID userId =
        "OWNER".equals(role)
            ? UUID.randomUUID()
            : TestStaff.assignedTo(jdbc, tenant.id(), tenant.locationId());
    String token =
        tokens
            .issueForTenant(TokenAudience.STAFF, userId, tenant.id(), List.of(role), true)
            .value();
    return request
        .with(csrf())
        .header("X-Tenant", tenant.slug())
        .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token));
  }

  private static Mqtt3BlockingClient client(String username, String password) {
    return MqttClient.builder()
        .useMqttVersion3()
        .identifier("test-" + UUID.randomUUID())
        .serverHost(BROKER.getHost())
        .serverPort(BROKER.getMappedPort(1883))
        .simpleAuth()
        .username(username)
        .password(password.getBytes(StandardCharsets.UTF_8))
        .applySimpleAuth()
        .buildBlocking();
  }

  private static Mqtt3BlockingClient connect(String username, String password) {
    Mqtt3BlockingClient client = client(username, password);
    client.connect();
    return client;
  }

  private static void assertRefused(String username, String password) {
    assertThatThrownBy(() -> client(username, password).connect())
        .isInstanceOf(Mqtt3ConnAckException.class);
  }
}
