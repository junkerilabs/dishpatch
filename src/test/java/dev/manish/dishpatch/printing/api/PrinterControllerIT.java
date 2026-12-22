package dev.manish.dishpatch.printing.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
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
import java.util.List;
import java.util.UUID;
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
    String id = addedId(owner, cpuId);

    sightings.record(new PrinterMessage(PrinterMessage.Type.HEARTBEAT, cpuId, "1803", ""));

    mvc.perform(as(owner, "STAFF", get(PRINTER, owner.locationId(), id)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.online").value(true))
        .andExpect(jsonPath("$.lastSeenAt").isNotEmpty())
        .andExpect(jsonPath("$.problems[0]").value("OUT_OF_PAPER"))
        .andExpect(jsonPath("$.problems[1]").value("COVER_OPEN"))
        .andExpect(jsonPath("$.connection").value("CELLULAR"))
        .andExpect(matchesContract());

    sightings.record(new PrinterMessage(PrinterMessage.Type.OFFLINE, cpuId, "", ""));

    mvc.perform(as(owner, "STAFF", get(PRINTER, owner.locationId(), id)))
        .andExpect(jsonPath("$.online").value(false))
        .andExpect(jsonPath("$.problems[0]").value("OUT_OF_PAPER"));
  }

  @Test
  void add_cpuIdAlreadyAddedByAnotherTenant_isConflict() throws Exception {
    String cpuId = newCpuId();
    addedId(other, cpuId);

    add(owner, "OWNER", cpuId, "Kitchen", "KITCHEN")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("PRINTER_ALREADY_ADDED"))
        .andExpect(matchesContract());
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

  private Tenant newTenant() {
    UUID id = UUID.randomUUID();
    String slug = "printers-" + id;
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(id, slug, slug)
        .update();
    return new Tenant(id, slug, TestLocations.insert(jdbc, id));
  }

  private static final String PRINTER = "/api/v1/locations/{locationId}/printers/{printerId}";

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
