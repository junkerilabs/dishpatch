package dev.manish.dishpatch.printing.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.printing.domain.PrinterMessage;
import dev.manish.dishpatch.printing.infrastructure.PrinterSightings;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * The printer endpoints through the whole filter chain against Postgres (KAN-139). Each test uses
 * its own tenants, so nothing is cleaned up.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class PrinterControllerIT {

  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private PrinterSightings sightings;
  @Autowired private DataSource dataSource;
  @Autowired private PasswordEncoder passwordEncoder;

  private JdbcClient jdbc;
  private Tenant owner;
  private Tenant other;

  /** A tenant with one location. */
  private record Tenant(UUID id, String slug, UUID locationId) {}

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
    owner = newTenant();
    other = newTenant();
  }

  @Test
  void add_asManager_isCreatedOffline_andListedForStaff() throws Exception {
    String cpuId = newCpuId();

    String body =
        add(owner, "MANAGER", cpuId, "  Kitchen  ", "KITCHEN")
            .andExpect(status().isCreated())
            .andExpect(header().string(HttpHeaders.LOCATION, startsWithPrinters(owner)))
            .andExpect(jsonPath("$.cpuId").value(cpuId))
            .andExpect(jsonPath("$.name").value("Kitchen"))
            .andExpect(jsonPath("$.role").value("KITCHEN"))
            .andExpect(jsonPath("$.claimed").value(false))
            .andExpect(jsonPath("$.online").value(false))
            .andExpect(jsonPath("$.lastSeenAt").doesNotExist())
            .andExpect(jsonPath("$.problems").isEmpty())
            .andExpect(jsonPath("$.connection").value("UNKNOWN"))
            .andExpect(matchesContract())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String id = JsonMapper.shared().readTree(body).get("id").asString();

    mvc.perform(as(owner, "STAFF", get(printers(owner))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content[0].id").value(id))
        .andExpect(jsonPath("$.page.totalElements").value(1))
        .andExpect(matchesContract());
    mvc.perform(as(owner, "STAFF", get(PRINTER, owner.locationId(), id)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.name").value("Kitchen"))
        .andExpect(matchesContract());
  }

  @Test
  void get_afterHeartbeatWithProblems_isOnlineWithTheProblemsInBitOrder() throws Exception {
    String cpuId = newCpuId();
    String id = claimedId(owner, cpuId);

    sightings.record(
        new PrinterMessage(PrinterMessage.Type.HEARTBEAT, cpuId, "1803", ""),
        PrinterSightings.PLATFORM_BROKER);

    mvc.perform(as(owner, "STAFF", get(PRINTER, owner.locationId(), id)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.online").value(true))
        .andExpect(jsonPath("$.lastSeenAt").isNotEmpty())
        .andExpect(jsonPath("$.problems[0]").value("OUT_OF_PAPER"))
        .andExpect(jsonPath("$.problems[1]").value("COVER_OPEN"))
        .andExpect(jsonPath("$.connection").value("CELLULAR"))
        .andExpect(matchesContract());

    sightings.record(
        new PrinterMessage(PrinterMessage.Type.OFFLINE, cpuId, "", ""),
        PrinterSightings.PLATFORM_BROKER);

    mvc.perform(as(owner, "STAFF", get(PRINTER, owner.locationId(), id)))
        .andExpect(jsonPath("$.online").value(false))
        .andExpect(jsonPath("$.problems[0]").value("OUT_OF_PAPER"));
  }

  @Test
  void add_cpuIdClaimedByAnotherTenant_looksLikeAnyNewPrinter() throws Exception {
    String cpuId = newCpuId();
    claimedId(other, cpuId);
    sightings.record(
        new PrinterMessage(PrinterMessage.Type.HEARTBEAT, cpuId, "0000", ""),
        PrinterSightings.PLATFORM_BROKER);

    String id =
        JsonMapper.shared()
            .readTree(
                add(owner, "OWNER", cpuId, "Kitchen", "KITCHEN")
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.claimed").value(false))
                    .andExpect(jsonPath("$.online").value(false))
                    .andExpect(jsonPath("$.lastSeenAt").doesNotExist())
                    .andReturn()
                    .getResponse()
                    .getContentAsString())
            .get("id")
            .asString();

    // The printer is claimed elsewhere, so even its real code is refused, like a wrong one.
    setCode(id, CODE);
    claim(owner, id, CODE)
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("PRINTER_CLAIM_CODE_REJECTED"))
        .andExpect(matchesContract());
    mvc.perform(as(other, "STAFF", get(PRINTER, other.locationId(), otherPrinter(cpuId))))
        .andExpect(jsonPath("$.claimed").value(true));
  }

  @Test
  void add_cpuIdThisTenantAlreadyAdded_isConflict() throws Exception {
    String cpuId = newCpuId();
    addedId(owner, cpuId);

    add(owner, "OWNER", cpuId, "Bar", "RECEIPT")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PRINTER_ALREADY_ADDED"))
        .andExpect(matchesContract());
  }

  @Test
  void claim_withThePrintedCode_claimsThePrinter_andItsStatusShows() throws Exception {
    String cpuId = newCpuId();
    String id = addedId(owner, cpuId);
    setCode(id, CODE);

    claim(owner, id, CODE)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.claimed").value(true))
        .andExpect(matchesContract());
    sightings.record(
        new PrinterMessage(PrinterMessage.Type.HEARTBEAT, cpuId, "0000", ""),
        PrinterSightings.PLATFORM_BROKER);

    mvc.perform(as(owner, "STAFF", get(PRINTER, owner.locationId(), id)))
        .andExpect(jsonPath("$.online").value(true));
    claim(owner, id, CODE)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PRINTER_ALREADY_CLAIMED"))
        .andExpect(matchesContract());
    mvc.perform(as(owner, "MANAGER", post(PRINTER + "/claim-code", owner.locationId(), id)))
        .andExpect(status().isConflict())
        .andExpect(matchesContract());
  }

  @Test
  void claim_wrongCodeFiveTimes_usesTheCodeUp_andEachFailureIsAudited() throws Exception {
    String id = addedId(owner, newCpuId());
    setCode(id, CODE);

    for (int attempt = 0; attempt < 5; attempt++) {
      claim(owner, id, "00000000")
          .andExpect(status().isUnprocessableContent())
          .andExpect(jsonPath("$.code").value("PRINTER_CLAIM_CODE_REJECTED"));
    }

    claim(owner, id, CODE).andExpect(status().isUnprocessableContent());
    assertThat(
            jdbc.sql("select count(*) from audit_events where action = :action and target_id = :id")
                .param("action", "PRINTER_CLAIM_FAILED")
                .param("id", id)
                .query(Long.class)
                .single())
        .isEqualTo(6);
  }

  @Test
  void claim_fiveWrongCodesAtOnce_eachCounts_soTheRightCodeIsThenRefused() throws Exception {
    String id = addedId(owner, newCpuId());
    setCode(id, CODE);

    try (ExecutorService threads = Executors.newFixedThreadPool(5)) {
      List<Future<Integer>> guesses = new ArrayList<>();
      for (int attempt = 0; attempt < 5; attempt++) {
        guesses.add(
            threads.submit(
                () -> claim(owner, id, "00000000").andReturn().getResponse().getStatus()));
      }
      for (Future<Integer> guess : guesses) {
        assertThat(guess.get(30, TimeUnit.SECONDS)).isEqualTo(422);
      }
    }

    claim(owner, id, CODE).andExpect(status().isUnprocessableContent());
    assertThat(
            jdbc.sql("select claim_code_hash is null from printers where id = :id")
                .param("id", UUID.fromString(id))
                .query(Boolean.class)
                .single())
        .as("the fifth wrong code used the code up")
        .isTrue();
  }

  @Test
  void claimCode_onUnclaimedPrinter_isAccepted_andAudited() throws Exception {
    String id = addedId(owner, newCpuId());

    mvc.perform(as(owner, "MANAGER", post(PRINTER + "/claim-code", owner.locationId(), id)))
        .andExpect(status().isAccepted());
    mvc.perform(as(owner, "STAFF", post(PRINTER + "/claim-code", owner.locationId(), id)))
        .andExpect(status().isForbidden());
    assertThat(
            jdbc.sql("select count(*) from audit_events where action = :action and target_id = :id")
                .param("action", "PRINTER_CLAIM_CODE_REQUESTED")
                .param("id", id)
                .query(Long.class)
                .single())
        .isEqualTo(1);
  }

  @Test
  void add_invalidCpuId_isValidationFailure() throws Exception {
    add(owner, "OWNER", "Prn/#", "Kitchen", "KITCHEN")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.startsWith("cpuId")))
        .andExpect(matchesContract());
  }

  @Test
  void add_unknownOrArchivedLocation_isNotFound() throws Exception {
    mvc.perform(
            as(
                owner,
                "OWNER",
                post("/api/v1/locations/{id}/printers", UUID.randomUUID())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body(newCpuId(), "Kitchen", "KITCHEN"))))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(matchesContract());

    TestLocations.archive(jdbc, owner.locationId());
    add(owner, "OWNER", newCpuId(), "Kitchen", "KITCHEN").andExpect(status().isNotFound());
  }

  @Test
  void anotherTenantsLocationAndPrinter_areNotFound() throws Exception {
    String id = addedId(owner, newCpuId());

    mvc.perform(as(other, "OWNER", get("/api/v1/locations/{l}/printers", owner.locationId())))
        .andExpect(status().isNotFound());
    mvc.perform(
            as(other, "OWNER", get("/api/v1/locations/{l}/printers/{p}", other.locationId(), id)))
        .andExpect(status().isNotFound());
    mvc.perform(
            as(
                other,
                "OWNER",
                delete("/api/v1/locations/{l}/printers/{p}", other.locationId(), id)))
        .andExpect(status().isNotFound());
    mvc.perform(as(owner, "STAFF", get(PRINTER, owner.locationId(), id)))
        .andExpect(status().isOk());
  }

  @Test
  void remove_asManager_deletesThePrinter() throws Exception {
    String id = addedId(owner, newCpuId());

    mvc.perform(as(owner, "MANAGER", delete(PRINTER, owner.locationId(), id)))
        .andExpect(status().isNoContent());

    mvc.perform(as(owner, "STAFF", get(PRINTER, owner.locationId(), id)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(matchesContract());
    assertThat(
            jdbc.sql(
                    """
                    select action from audit_events
                    where tenant_id = ? and target_type = 'printer' and target_id = ?
                    order by created_at, id
                    """)
                .params(owner.id(), id)
                .query(String.class)
                .list())
        .containsExactly("PRINTER_ADDED", "PRINTER_REMOVED");
  }

  @Test
  void list_sortedByAnUnlistedProperty_isBadRequest() throws Exception {
    mvc.perform(as(owner, "STAFF", get(printers(owner)).param("sort", "cpuId")))
        .andExpect(status().isBadRequest());
  }

  @Test
  void add_asStaff_isRefused() throws Exception {
    add(owner, "STAFF", newCpuId(), "Kitchen", "KITCHEN").andExpect(status().isForbidden());
  }

  @Test
  void managerOfAnotherLocation_cannotSeeThisLocationsPrinters() throws Exception {
    UUID elsewhere = TestStaff.assignedTo(jdbc, owner.id(), TestLocations.insert(jdbc, owner.id()));
    String token =
        tokens
            .issueForTenant(TokenAudience.STAFF, elsewhere, owner.id(), List.of("MANAGER"), true)
            .value();

    mvc.perform(
            get(printers(owner))
                .header("X-Tenant", owner.slug())
                .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token)))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("LOCATION_NOT_ASSIGNED"));
  }

  @Test
  void brokerLogin_whilePrintingIsOff_isRefused() throws Exception {
    String id = claimedId(owner, newCpuId());

    mvc.perform(as(owner, "MANAGER", post(PRINTER + "/broker-login", owner.locationId(), id)))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PRINTING_OFF"))
        .andExpect(matchesContract());
  }

  @Test
  void brokerLogin_forAnotherRestaurantsPrinter_isNotFound() throws Exception {
    String id = claimedId(other, newCpuId());

    mvc.perform(as(owner, "OWNER", post(PRINTER + "/broker-login", owner.locationId(), id)))
        .andExpect(status().isNotFound());
  }

  private Tenant newTenant() {
    UUID id = UUID.randomUUID();
    String slug = "printers-" + id;
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(id, slug, slug)
        .update();
    return new Tenant(id, slug, TestLocations.insert(jdbc, id));
  }

  private static final String PRINTER = "/api/v1/locations/{locationId}/printers/{printerId}";
  private static final String CODE = "48201937";

  private static String newCpuId() {
    return UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase();
  }

  private static String printers(Tenant tenant) {
    return "/api/v1/locations/%s/printers".formatted(tenant.locationId());
  }

  private static org.hamcrest.Matcher<String> startsWithPrinters(Tenant tenant) {
    return org.hamcrest.Matchers.startsWith("%s/".formatted(printers(tenant)));
  }

  private ResultActions add(Tenant tenant, String role, String cpuId, String name, String kind)
      throws Exception {
    return mvc.perform(
        as(
            tenant,
            role,
            post(printers(tenant))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(cpuId, name, kind))));
  }

  private String addedId(Tenant tenant, String cpuId) throws Exception {
    String body =
        add(tenant, "OWNER", cpuId, "Kitchen", "KITCHEN")
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return JsonMapper.shared().readTree(body).get("id").asString();
  }

  /** Adds a printer and claims it, as a manager at the printer does with its printed code. */
  private String claimedId(Tenant tenant, String cpuId) throws Exception {
    String id = addedId(tenant, cpuId);
    setCode(id, CODE);
    claim(tenant, id, CODE).andExpect(status().isOk());
    return id;
  }

  /**
   * Stands in for the page the printer prints: no broker runs in these tests, so the code the
   * printer would have printed is set directly.
   */
  private void setCode(String printerId, String code) {
    jdbc.sql(
            """
            update printers
               set claim_code_hash = :hash,
                   claim_code_expires_at = now() + interval '15 minutes',
                   claim_attempts = 0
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

  private String otherPrinter(String cpuId) {
    return jdbc.sql("select id from printers where cpu_id = :cpuId and tenant_id = :tenantId")
        .param("cpuId", cpuId)
        .param("tenantId", other.id())
        .query(UUID.class)
        .single()
        .toString();
  }

  private static String body(String cpuId, String name, String role) {
    return "{\"cpuId\": \"%s\", \"name\": \"%s\", \"role\": \"%s\"}".formatted(cpuId, name, role);
  }

  private MockHttpServletRequestBuilder as(
      Tenant tenant, String role, MockHttpServletRequestBuilder request) {
    // Staff and managers work at the tenant's location; owners act at every location (BR-007).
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
}
