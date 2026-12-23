package dev.manish.dishpatch.printing.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TestStaff;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.hamcrest.Matchers;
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

/**
 * The print settings endpoints through the whole filter chain against Postgres (KAN-140). Each test
 * uses its own tenants, so nothing is cleaned up.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class PrinterSettingsControllerIT {

  private static final String CHANGED =
      """
      {"autoPrint": "ON_ACCEPTED", "customerCopies": 2, "kitchenCopies": 1,
       "charset": "WINDOWS_1252", "codeTable": 16,
       "receipt": {"headerText": "Order online at momo.example", "footerText": "Dhanyabad!",
                   "fullCustomerName": true, "largeItems": false,
                   "hiddenSections": ["TOTALS_BREAKDOWN", "ITEM_PRICES"]}}
      """;

  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer tokens;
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
  void get_nothingSaved_isTheDefaultsAtVersionZero() throws Exception {
    mvc.perform(as(owner, "MANAGER", get(settings(owner))))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
        .andExpect(jsonPath("$.autoPrint").value("ON_PLACED"))
        .andExpect(jsonPath("$.customerCopies").value(1))
        .andExpect(jsonPath("$.kitchenCopies").value(0))
        .andExpect(jsonPath("$.charset").value("ASCII"))
        .andExpect(jsonPath("$.receipt.headerText").value(""))
        .andExpect(jsonPath("$.receipt.hiddenSections").isEmpty())
        .andExpect(matchesContract());
  }

  @Test
  void replace_fromTheDefaults_savesAudits_andTheNextChangeNeedsTheNewTag() throws Exception {
    replace(owner, "\"0\"", CHANGED)
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.autoPrint").value("ON_ACCEPTED"))
        .andExpect(jsonPath("$.receipt.hiddenSections[0]").value("ITEM_PRICES"))
        .andExpect(jsonPath("$.receipt.hiddenSections[1]").value("TOTALS_BREAKDOWN"))
        .andExpect(matchesContract());

    mvc.perform(as(owner, "OWNER", get(settings(owner))))
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.receipt.footerText").value("Dhanyabad!"))
        .andExpect(jsonPath("$.codeTable").value(16));
    replace(owner, "\"0\"", CHANGED)
        .andExpect(status().isPreconditionFailed())
        .andExpect(matchesContract());
    replace(owner, "\"1\"", CHANGED.replace("\"kitchenCopies\": 1", "\"kitchenCopies\": 3"))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.ETAG, "\"2\""))
        .andExpect(jsonPath("$.kitchenCopies").value(3));

    List<String> audited =
        jdbc.sql(
                "select action from audit_events where tenant_id = ? and target_id = ?"
                    + " order by created_at")
            .params(owner.id(), owner.locationId().toString())
            .query(String.class)
            .list();
    assertThat(audited).containsExactly("PRINTER_SETTINGS_CHANGED", "PRINTER_SETTINGS_CHANGED");
  }

  @Test
  void replace_missingTag_isPreconditionRequired() throws Exception {
    mvc.perform(
            as(owner, "MANAGER", put(settings(owner)))
                .contentType(MediaType.APPLICATION_JSON)
                .content(CHANGED))
        .andExpect(status().isPreconditionRequired())
        .andExpect(matchesContract());
  }

  @Test
  void replace_outOfRange_isValidationFailure() throws Exception {
    replace(owner, "\"0\"", CHANGED.replace("\"customerCopies\": 2", "\"customerCopies\": 9"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.detail").value(Matchers.startsWith("customerCopies")))
        .andExpect(matchesContract());
    replace(owner, "\"0\"", "{\"autoPrint\": \"OFF\"}")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void replace_receiptWithoutTextsOrSections_meansNone() throws Exception {
    replace(
            owner,
            "\"0\"",
            """
            {"autoPrint": "OFF", "customerCopies": 0, "kitchenCopies": 1, "charset": "ASCII",
             "codeTable": 0,
             "receipt": {"fullCustomerName": false, "largeItems": true, "hiddenSections": [null]}}
            """)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.receipt.headerText").value(""))
        .andExpect(jsonPath("$.receipt.largeItems").value(true))
        .andExpect(jsonPath("$.receipt.hiddenSections").isEmpty());
  }

  @Test
  void anotherTenantsOrArchivedLocation_isNotFound() throws Exception {
    mvc.perform(
            as(other, "OWNER", get("/api/v1/locations/{l}/printer-settings", owner.locationId())))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("NOT_FOUND"))
        .andExpect(matchesContract());

    jdbc.sql("update locations set archived_at = now() where id = ?")
        .param(owner.locationId())
        .update();
    replace(owner, "\"0\"", CHANGED).andExpect(status().isNotFound()).andExpect(matchesContract());
  }

  @Test
  void staff_mayNotReadOrChange() throws Exception {
    mvc.perform(as(owner, "STAFF", get(settings(owner)))).andExpect(status().isForbidden());
  }

  @Test
  void managerOfAnotherLocation_cannotReadThisLocationsSettings() throws Exception {
    UUID elsewhere = TestStaff.assignedTo(jdbc, owner.id(), TestLocations.insert(jdbc, owner.id()));
    String token =
        tokens
            .issueForTenant(TokenAudience.STAFF, elsewhere, owner.id(), List.of("MANAGER"), true)
            .value();

    mvc.perform(
            get(settings(owner))
                .header("X-Tenant", owner.slug())
                .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token)))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("LOCATION_NOT_ASSIGNED"));
  }

  private Tenant newTenant() {
    UUID id = UUID.randomUUID();
    String slug = "print-settings-" + id;
    jdbc.sql("insert into tenants (id, slug, name) values (?, ?, ?)")
        .params(id, slug, slug)
        .update();
    return new Tenant(id, slug, TestLocations.insert(jdbc, id));
  }

  private static String settings(Tenant tenant) {
    return "/api/v1/locations/%s/printer-settings".formatted(tenant.locationId());
  }

  private ResultActions replace(Tenant tenant, String ifMatch, String body) throws Exception {
    return mvc.perform(
        as(tenant, "MANAGER", put(settings(tenant)))
            .contentType(MediaType.APPLICATION_JSON)
            .header(HttpHeaders.IF_MATCH, ifMatch)
            .content(body));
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
        .header("X-Tenant", tenant.slug())
        .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token));
  }
}
