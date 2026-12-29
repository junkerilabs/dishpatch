package dev.manish.dishpatch.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.manish.dishpatch.identity.domain.Role;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.printing.infrastructure.FakePrinter;
import dev.manish.dishpatch.printing.infrastructure.MosquittoContainer;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestLocations;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient.ResponseSpec;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * An owner moves a location to the restaurant's own printer broker and back, with two live
 * Mosquitto brokers: the platform's and the restaurant's (KAN-210). The same printer account exists
 * on both, so what each broker's printer reads shows where a job went.
 */
@Testcontainers
class PrinterBrokerE2eIT extends ApiE2eTest {

  @Container static final MosquittoContainer PLATFORM = new MosquittoContainer();
  @Container static final MosquittoContainer OWN = new MosquittoContainer();

  private static final Duration PATIENCE = Duration.ofSeconds(20);
  private static final Pattern PLATFORM_CLIENT = Pattern.compile("dishpatch-[0-9a-f-]{36}");
  private static final Pattern PRINTED_CODE = Pattern.compile("(?<!\\d)\\d{8}(?!\\d)");
  private static final String CPU_ID = MosquittoContainer.PRINTER;
  private static final String NEW_CPU_ID = MosquittoContainer.OTHER_PRINTER;

  @Autowired private DataSource dataSource;

  private JdbcClient jdbc;
  private ApiSession owner;
  private ApiSession manager;
  private UUID locationId;
  private String broker;
  private String printer;

  @DynamicPropertySource
  static void printing(DynamicPropertyRegistry registry) {
    registry.add("dishpatch.printing.enabled", () -> "true");
    registry.add("dishpatch.printing.host", PLATFORM::getHost);
    registry.add("dishpatch.printing.port", () -> PLATFORM.getMappedPort(1883));
    registry.add("dishpatch.printing.tls", () -> "false");
    registry.add("dishpatch.printing.username", () -> MosquittoContainer.WORKER);
    registry.add("dishpatch.printing.password", () -> MosquittoContainer.WORKER_PASSWORD);
    registry.add("dishpatch.printing.ack-timeout", () -> "3s");
    registry.add("dishpatch.printing.max-attempts", () -> "1");
    registry.add("dishpatch.printing.own-brokers.allow-unsafe", () -> "true");
    registry.add("dishpatch.printing.own-brokers.check-interval", () -> "300ms");
  }

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
    Tenant tenant = newTenant();
    String ownerEmail = newEmail();
    String managerEmail = newEmail();
    saveUser(tenant, ownerEmail, Role.OWNER);
    final UUID managerId = saveUser(tenant, managerEmail, Role.MANAGER).getId();
    owner = browser(tenant);
    owner.signIn(ownerEmail, PASSWORD);
    manager = browser(tenant);
    manager.signIn(managerEmail, PASSWORD);
    locationId = TestLocations.insert(jdbc, tenant.getId());
    owner
        .send(
            HttpMethod.PUT,
            "/api/v1/locations/%s/staff/%s".formatted(locationId, managerId),
            null,
            headers -> {})
        .expectStatus()
        .isNoContent();
    broker = "/api/v1/admin/locations/%s/printer-broker".formatted(locationId);
    UUID printerId = UUID.randomUUID();
    jdbc.sql("update printers set claimed_at = null where cpu_id in (?, ?)")
        .params(CPU_ID, NEW_CPU_ID)
        .update();
    jdbc.sql(
            """
            insert into printers (id, tenant_id, location_id, cpu_id, name, role, claimed_at)
            values (?, ?, ?, ?, 'Counter', 'RECEIPT', now())
            """)
        .params(printerId, tenant.getId(), locationId, CPU_ID)
        .update();
    printer = "/api/v1/locations/%s/printers/%s".formatted(locationId, printerId);
  }

  @Test
  void owner_movesTheLocationToItsOwnBroker_changesIt_andGoesBack() {
    try (FakePrinter platformPrinter = printerAt(PLATFORM);
        FakePrinter ownPrinter = printerAt(OWN)) {
      expectBroker(owner.get(broker), "\"0\"", false);
      manager.get(broker).expectStatus().isForbidden();
      heartbeatShowsOnline(platformPrinter);

      // A broker that fails its test is never saved.
      use("\"0\"", request(TestData.password()))
          .expectStatus()
          .isEqualTo(422)
          .expectBody()
          .jsonPath("$.code")
          .isEqualTo("PRINTER_BROKER_REFUSED");
      expectBroker(owner.get(broker), "\"0\"", false);

      expectBroker(use("\"0\"", request(MosquittoContainer.WORKER_PASSWORD)), "\"1\"", true);
      forgetSightings();
      heartbeatShowsOnline(ownPrinter);
      testPrintArrivesAt(ownPrinter);
      assertThat(platformPrinter.jobs()).isEmpty();

      // The saved password goes with the same server, and the new settings are used at once.
      Map<String, Object> otherTopic = request(null);
      otherTopic.put("replyTopic", "replies");
      expectBroker(use("\"1\"", otherTopic), "\"2\"", true);
      testPrintArrivesAt(ownPrinter);
      assertThat(ownPrinter.jobs().getLast().replyTopic()).isEqualTo("replies");
      onlyOneConnectionIsLeft();

      owner.send(HttpMethod.DELETE, broker, null, headers -> {}).expectStatus().isNoContent();
      expectBroker(owner.get(broker), "\"0\"", false);
      final int jobsOnOwnBroker = ownPrinter.jobs().size();
      // Its claim counted on the restaurant's own broker only.
      expectClaimed(manager, printer, false);
      int jobsBefore = platformPrinter.jobs().size();
      manager.post(printer + "/claim-code", null).expectStatus().isAccepted();
      claimWithNextCode(printer, platformPrinter, jobsBefore);
      testPrintArrivesAt(platformPrinter);
      assertThat(ownPrinter.jobs()).hasSize(jobsOnOwnBroker);
      await().atMost(PATIENCE).untilAsserted(() -> assertThat(connectionsToOwnBroker()).isZero());
      assertThat(auditedActions())
          .containsExactly(
              "PRINTER_BROKER_CHANGED", "PRINTER_BROKER_CHANGED", "PRINTER_BROKER_REMOVED");
    }
  }

  @Test
  void claim_throughTheRestaurantsOwnBroker_countsOnlyThere() {
    try (FakePrinter ownPrinter = printerAt(OWN, NEW_CPU_ID);
        FakePrinter platformPrinter = printerAt(PLATFORM, NEW_CPU_ID)) {
      expectBroker(use("\"0\"", request(MosquittoContainer.WORKER_PASSWORD)), "\"1\"", true);
      final ApiSession firstOwner = owner;
      final ApiSession firstManager = manager;
      final String firstBroker = broker;
      final String firstPrinter = claimWithPrintedCode(ownPrinter);
      assertThat(platformPrinter.jobs()).isEmpty();

      // Another restaurant has the printer with this CPU id on the platform's broker.
      setUp();
      final String secondPrinter = claimWithPrintedCode(platformPrinter);

      firstOwner
          .send(HttpMethod.DELETE, firstBroker, null, headers -> {})
          .expectStatus()
          .isNoContent();
      expectClaimed(firstManager, firstPrinter, false);
      expectClaimed(manager, secondPrinter, true);
      firstManager
          .post(firstPrinter + "/broker-login", null)
          .expectStatus()
          .isEqualTo(409)
          .expectBody()
          .jsonPath("$.code")
          .isEqualTo("PRINTER_NOT_CLAIMED");
    }
  }

  @Test
  void requestsThatCannotWork_areRefusedBeforeAnyConnection() {
    Map<String, Object> request = request(MosquittoContainer.WORKER_PASSWORD);

    use("\"7\"", request).expectStatus().isEqualTo(412);
    owner.send(HttpMethod.PUT, broker, request, headers -> {}).expectStatus().isEqualTo(428);
    use("\"0\"", request(null))
        .expectStatus()
        .isEqualTo(422)
        .expectBody()
        .jsonPath("$.code")
        .isEqualTo("PRINTER_BROKER_PASSWORD_REQUIRED");
    Map<String, Object> address = request(MosquittoContainer.WORKER_PASSWORD);
    address.put("host", "https://mqtt.example.com");
    use("\"0\"", address).expectStatus().isBadRequest();
    manager
        .send(
            HttpMethod.PUT, broker, request, headers -> headers.set(HttpHeaders.IF_MATCH, "\"0\""))
        .expectStatus()
        .isForbidden();
    owner
        .get("/api/v1/admin/locations/%s/printer-broker".formatted(UUID.randomUUID()))
        .expectStatus()
        .isNotFound();
    expectBroker(owner.get(broker), "\"0\"", false);
  }

  private static FakePrinter printerAt(MosquittoContainer server) {
    return printerAt(server, CPU_ID);
  }

  private static FakePrinter printerAt(MosquittoContainer server, String cpuId) {
    return new FakePrinter(
        server,
        cpuId,
        (n, ticket) ->
            List.of(
                "3;[%s];9800;%s-Received".formatted(cpuId, ticket),
                "4;[%s];9800;%s".formatted(cpuId, ticket)));
  }

  /** Adds the new printer and claims it with the code that comes out of it. */
  private String claimWithPrintedCode(FakePrinter printer) {
    int before = printer.jobs().size();
    String added =
        manager
            .post(
                "/api/v1/locations/%s/printers".formatted(locationId),
                Map.of("cpuId", NEW_CPU_ID, "name", "Kitchen", "role", "KITCHEN"))
            .expectStatus()
            .isCreated()
            .expectBody()
            .returnResult()
            .getResponseHeaders()
            .getLocation()
            .getPath();
    claimWithNextCode(added, printer, before);
    return added;
  }

  /** Types in the code on the page that comes out after the first jobs. */
  private void claimWithNextCode(String added, FakePrinter from, int jobsBefore) {
    await().atMost(PATIENCE).until(() -> from.jobs().size() > jobsBefore);
    String page =
        new String(
            HexFormat.of().parseHex(from.jobs().getLast().contentHex()), StandardCharsets.US_ASCII);
    Matcher code = PRINTED_CODE.matcher(page);
    assertThat(code.find()).as(page).isTrue();
    manager.post(added + "/claim", Map.of("code", code.group())).expectStatus().isOk();
    expectClaimed(manager, added, true);
  }

  private static void expectClaimed(ApiSession manager, String printer, boolean claimed) {
    manager
        .get(printer)
        .expectStatus()
        .isOk()
        .expectBody()
        .jsonPath("$.claimed")
        .isEqualTo(claimed);
  }

  private ResponseSpec use(String version, Map<String, Object> request) {
    return owner.send(
        HttpMethod.PUT, broker, request, headers -> headers.set(HttpHeaders.IF_MATCH, version));
  }

  private static Map<String, Object> request(String password) {
    Map<String, Object> request = new HashMap<>();
    request.put("host", OWN.getHost());
    request.put("port", OWN.getMappedPort(1883));
    request.put("tls", false);
    request.put("username", MosquittoContainer.WORKER);
    if (password != null) {
      request.put("password", password);
    }
    return request;
  }

  private static void expectBroker(ResponseSpec response, String version, boolean own) {
    response
        .expectStatus()
        .isOk()
        .expectHeader()
        .valueEquals(HttpHeaders.ETAG, version)
        .expectBody()
        .jsonPath("$.ownBroker")
        .isEqualTo(own)
        .jsonPath("$.password")
        .doesNotExist();
  }

  private void heartbeatShowsOnline(FakePrinter from) {
    await()
        .atMost(PATIENCE)
        .untilAsserted(() -> {
          from.heartbeat("9800");
          manager
              .get(printer)
              .expectStatus()
              .isOk()
              .expectBody()
              .jsonPath("$.online")
              .isEqualTo(true);
        });
  }

  private void forgetSightings() {
    jdbc.sql("update printers set last_seen_at = null where cpu_id = ?").param(CPU_ID).update();
    manager.get(printer).expectBody().jsonPath("$.online").isEqualTo(false);
  }

  private void testPrintArrivesAt(FakePrinter expected) {
    int before = expected.jobs().size();
    manager.post("%s/test-print".formatted(printer), null).expectStatus().isAccepted();
    await().atMost(PATIENCE).untilAsserted(() -> assertThat(expected.jobs()).hasSize(before + 1));
  }

  private static void onlyOneConnectionIsLeft() {
    await().atMost(PATIENCE).untilAsserted(() -> assertThat(connectionsToOwnBroker()).isOne());
  }

  /** The platform's connections open at the restaurant's broker, read from the broker's log. */
  private static int connectionsToOwnBroker() {
    Set<String> open = new HashSet<>();
    OWN.getLogs()
        .lines()
        .forEach(line -> {
          Matcher client = PLATFORM_CLIENT.matcher(line);
          if (client.find()) {
            if (line.contains("New client connected")) {
              open.add(client.group());
            } else if (line.contains("disconnected")) {
              open.remove(client.group());
            }
          }
        });
    return open.size();
  }

  private List<String> auditedActions() {
    return jdbc.sql(
            "select action from audit_events where target_id = ? and action like 'PRINTER_BROKER%'"
                + " order by created_at")
        .param(locationId.toString())
        .query(String.class)
        .list();
  }
}
