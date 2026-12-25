package dev.manish.dishpatch.location.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestStaff;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/** Staff location management through the whole filter chain against Postgres (KAN-76). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class LocationManagementIT {

  private static final String ADMIN = "/api/v1/admin/locations";

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenants;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;

  private Tenant tenant;

  @BeforeEach
  void setUp() {
    tenant = tenants.save(new Tenant("adm-%s".formatted(UUID.randomUUID()), "Location admin"));
  }

  @Test
  void create_byOwner_opensTheLocationWithItsEtagAndAuditsIt() throws Exception {
    MvcResult result =
        as("OWNER", post(ADMIN).content(newLocation("main-street")))
            .andExpect(status().isCreated())
            .andExpect(matchesContract())
            .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
            .andExpect(jsonPath("$.slug").value("main-street"))
            .andExpect(jsonPath("$.timeZone").value("America/New_York"))
            .andExpect(jsonPath("$.acceptingOrders").value(true))
            .andExpect(jsonPath("$.weeklyHours").isEmpty())
            .andReturn();
    String id = json.readTree(result.getResponse().getContentAsString()).get("id").asString();

    assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION))
        .endsWith("%s/%s".formatted(ADMIN, id));
    assertThat(auditActions(id)).containsExactly("LOCATION_CREATED");
  }

  @Test
  void create_takenSlug_isConflict() throws Exception {
    create("main-street");

    as("OWNER", post(ADMIN).content(newLocation("main-street")))
        .andExpect(status().isConflict())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("LOCATION_SLUG_TAKEN"));
  }

  @Test
  void create_unknownTimeZone_isBadRequest() throws Exception {
    as("OWNER", post(ADMIN).content(newLocation("main").replace("America/New_York", "Mars/Base")))
        .andExpect(status().isBadRequest())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("INVALID_TIME_ZONE"));
  }

  /** Unknown, without cents and with three decimals: money here keeps two (KAN-279). */
  @ParameterizedTest
  @ValueSource(strings = {"XXX", "JPY", "KWD"})
  void create_currencyWithoutTwoDecimals_isBadRequest(String currency) throws Exception {
    as(
            "OWNER",
            post(ADMIN)
                .content(newLocation("main").replace("\"USD\"", "\"%s\"".formatted(currency))))
        .andExpect(status().isBadRequest())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("INVALID_CURRENCY"));
  }

  @Test
  void create_badPhoneAndSlug_isValidationFailed() throws Exception {
    as("OWNER", post(ADMIN).content(newLocation("Main Street").replace("+12125550123", "555-0123")))
        .andExpect(status().isBadRequest())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.errors.length()").value(2));
  }

  @Test
  void update_changesDetailsAndTheStorefrontSeesItAtOnce() throws Exception {
    String id = create("main");
    mvc.perform(get("/api/v1/locations/{id}", id).header("X-Tenant", tenant.getSlug()))
        .andExpect(jsonPath("$.name").value("Main Street"));

    as(
            "OWNER",
            put("%s/%s".formatted(ADMIN, id))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(details()))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.name").value("Uptown"))
        .andExpect(jsonPath("$.taxRate").value("0.08875"))
        .andExpect(jsonPath("$.deliveryFee").value("4.99"))
        .andExpect(jsonPath("$.settings.tips.percentages[0]").value(12))
        .andExpect(jsonPath("$.termsOfService").value("Be nice."));

    mvc.perform(get("/api/v1/locations/{id}", id).header("X-Tenant", tenant.getSlug()))
        .andExpect(jsonPath("$.name").value("Uptown"))
        .andExpect(jsonPath("$.deliveryFee.amount").value("4.99"));
    assertThat(auditActions(id)).containsExactly("LOCATION_CREATED", "LOCATION_UPDATED");
  }

  @Test
  void update_ofTaxFeeOrLegalText_isForOwnersOnly() throws Exception {
    String id = create("main");
    String path = "%s/%s".formatted(ADMIN, id);
    as("OWNER", put(path).header(HttpHeaders.IF_MATCH, "\"0\"").content(details()))
        .andExpect(status().isOk());

    for (String changed :
        List.of(
            details().replace("0.08875", "0.09"),
            details().replace("\"1.50\"", "\"2.50\""),
            details().replace("Be nice.", "Be nicer."),
            details().replace("\"Be nice.\"", "null"),
            details().replace("\"Be nice.\"", "\"Be nice.\", \"privacyPolicy\": \"None.\""))) {
      asManagerOf(id, put(path).header(HttpHeaders.IF_MATCH, "\"1\"").content(changed))
          .andExpect(status().isForbidden())
          .andExpect(matchesContract())
          .andExpect(jsonPath("$.code").value("OWNERS_ONLY"));
    }

    asManagerOf(
            id,
            put(path)
                .header(HttpHeaders.IF_MATCH, "\"1\"")
                .content(details().replace("4.99", "5.99")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.deliveryFee").value("5.99"))
        .andExpect(jsonPath("$.taxRate").value("0.08875"));
  }

  @Test
  void update_autoAcceptOrders_startsOn_changesWithTheRest_andStaysWhenLeftOut() throws Exception {
    String id = create("main");
    String path = "%s/%s".formatted(ADMIN, id);
    asManagerOf(id, get(path)).andExpect(jsonPath("$.autoAcceptOrders").value(true));

    as(
            "OWNER",
            put(path)
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(
                    details()
                        .replace(
                            "\"sendOrderEmails\": true",
                            "\"sendOrderEmails\": true, \"autoAcceptOrders\": false")))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.autoAcceptOrders").value(false));
    asManagerOf(id, put(path).header(HttpHeaders.IF_MATCH, "\"1\"").content(details()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.autoAcceptOrders").value(false));
    assertThat(auditActions(id))
        .containsExactly("LOCATION_CREATED", "LOCATION_UPDATED", "LOCATION_UPDATED");
  }

  @Test
  void update_staleOrMissingIfMatch_isRefused() throws Exception {
    String id = create("main");

    as(
            "OWNER",
            put("%s/%s".formatted(ADMIN, id))
                .header(HttpHeaders.IF_MATCH, "\"7\"")
                .content(details()))
        .andExpect(status().isPreconditionFailed())
        .andExpect(matchesContract());
    as("OWNER", put("%s/%s".formatted(ADMIN, id)).content(details()))
        .andExpect(status().isPreconditionRequired())
        .andExpect(matchesContract());
  }

  @Test
  void replaceHours_setsTheWeekAndRefusesWindowsWithNoLength() throws Exception {
    String id = create("main");

    as(
            "OWNER",
            put("%s/%s/hours".formatted(ADMIN, id))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(
                    """
                    {"windows": [
                      {"day": "MONDAY", "opensAt": "11:00:00", "closesAt": "14:00:00"},
                      {"day": "FRIDAY", "opensAt": "18:00:00", "closesAt": "02:00:00"}
                    ]}
                    """))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.weeklyHours.length()").value(2))
        .andExpect(jsonPath("$.weeklyHours[1].closesAt").value("02:00:00"));

    as(
            "OWNER",
            put("%s/%s/hours".formatted(ADMIN, id))
                .header(HttpHeaders.IF_MATCH, "\"1\"")
                .content(
                    """
                    {"windows": [{"day": "MONDAY", "opensAt": "09:00:00", "closesAt": "09:00:00"}]}
                    """))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void specialHours_setReplaceAndRemove_showInTheStorefront() throws Exception {
    String id = create("main");
    String date = LocalDate.now().plusDays(5).toString();

    as(
            "OWNER",
            put("%s/%s/special-hours/%s".formatted(ADMIN, id, date))
                .content("{\"note\": \"Closed\"}"))
        .andExpect(status().isNoContent())
        .andExpect(matchesContract());
    as(
            "OWNER",
            put("%s/%s/special-hours/%s".formatted(ADMIN, id, date))
                .content("{\"opensAt\": \"11:00:00\", \"closesAt\": \"15:00:00\"}"))
        .andExpect(status().isNoContent());
    mvc.perform(get("/api/v1/locations/{id}", id).header("X-Tenant", tenant.getSlug()))
        .andExpect(jsonPath("$.specialHours.length()").value(1))
        .andExpect(jsonPath("$.specialHours[0].opensAt").value("11:00:00"));

    as("OWNER", delete("%s/%s/special-hours/%s".formatted(ADMIN, id, date)))
        .andExpect(status().isNoContent())
        .andExpect(matchesContract());
    mvc.perform(get("/api/v1/locations/{id}", id).header("X-Tenant", tenant.getSlug()))
        .andExpect(jsonPath("$.specialHours").isEmpty());
  }

  @Test
  void specialHours_onlyOneTime_isValidationFailed() throws Exception {
    String id = create("main");

    as(
            "OWNER",
            put("%s/%s/special-hours/2027-01-01".formatted(ADMIN, id))
                .content("{\"opensAt\": \"11:00:00\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void closeEarly_forTheRestOfTheDay_closesTheStorefrontUntilMidnightAndReopenEndsIt()
      throws Exception {
    String id = create("main");
    allDayEveryDay(id);
    mvc.perform(get("/api/v1/locations/{id}", id).header("X-Tenant", tenant.getSlug()))
        .andExpect(jsonPath("$.openNow").value(true));

    asManagerOf(id, post("%s/%s/closure".formatted(ADMIN, id)).content("{}"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.closedUntil").exists());
    mvc.perform(get("/api/v1/locations/{id}", id).header("X-Tenant", tenant.getSlug()))
        .andExpect(jsonPath("$.openNow").value(false))
        .andExpect(jsonPath("$.nextOpening").exists());

    asManagerOf(id, delete("%s/%s/closure".formatted(ADMIN, id)))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.closedUntil").doesNotExist());
    mvc.perform(get("/api/v1/locations/{id}", id).header("X-Tenant", tenant.getSlug()))
        .andExpect(jsonPath("$.openNow").value(true));
    assertThat(auditActions(id)).contains("LOCATION_CLOSED_EARLY", "LOCATION_REOPENED");
  }

  @Test
  void closeEarly_untilGivenTime_storesIt() throws Exception {
    String id = create("main");
    String until =
        Instant.now().plus(Duration.ofHours(3)).truncatedTo(ChronoUnit.SECONDS).toString();

    as(
            "OWNER",
            post("%s/%s/closure".formatted(ADMIN, id))
                .content("{\"until\": \"%s\"}".formatted(until)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.closedUntil").exists());
  }

  @Test
  void closeEarly_inThePastOrOverWeekAhead_isRefused() throws Exception {
    String id = create("main");

    for (String until :
        List.of("2020-01-01T00:00:00Z", Instant.now().plus(Duration.ofDays(8)).toString())) {
      as(
              "OWNER",
              post("%s/%s/closure".formatted(ADMIN, id))
                  .content("{\"until\": \"%s\"}".formatted(until)))
          .andExpect(status().isUnprocessableContent())
          .andExpect(matchesContract())
          .andExpect(jsonPath("$.code").value("INVALID_CLOSURE"));
    }
  }

  @Test
  void archive_byOwner_removesItFromTheStorefrontAndStaffLists() throws Exception {
    String id = create("main");

    as("OWNER", delete("%s/%s".formatted(ADMIN, id)).header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isNoContent())
        .andExpect(matchesContract());

    as("OWNER", get("%s/%s".formatted(ADMIN, id)))
        .andExpect(status().isNotFound())
        .andExpect(matchesContract());
    as("OWNER", get(ADMIN)).andExpect(jsonPath("$.content").isEmpty());
    mvc.perform(get("/api/v1/locations/{id}", id).header("X-Tenant", tenant.getSlug()))
        .andExpect(status().isNotFound());
    assertThat(auditActions(id)).containsExactly("LOCATION_CREATED", "LOCATION_ARCHIVED");
  }

  @Test
  void managerAndStaff_areRefusedWhatTheyMayNotDo() throws Exception {
    String id = create("main");

    as("MANAGER", post(ADMIN).content("{}")).andExpect(status().isForbidden());
    as("MANAGER", delete("%s/%s".formatted(ADMIN, id)).header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isForbidden());
    as("STAFF", get("%s/%s".formatted(ADMIN, id))).andExpect(status().isForbidden());
    as("CUSTOMER", get(ADMIN)).andExpect(status().isForbidden());
  }

  @Test
  void managerOfAnotherLocation_isRefusedThisLocation() throws Exception {
    String id = create("main");
    String elsewhere = create("uptown");
    String date = LocalDate.now().plusDays(5).toString();

    for (MockHttpServletRequestBuilder request :
        List.of(
            get("%s/%s".formatted(ADMIN, id)),
            put("%s/%s".formatted(ADMIN, id))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(details()),
            put("%s/%s/hours".formatted(ADMIN, id))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content("{\"windows\": []}"),
            put("%s/%s/special-hours/%s".formatted(ADMIN, id, date))
                .content("{\"note\": \"Closed\"}"),
            delete("%s/%s/special-hours/%s".formatted(ADMIN, id, date)),
            post("%s/%s/closure".formatted(ADMIN, id)).content("{}"),
            delete("%s/%s/closure".formatted(ADMIN, id)))) {
      asManagerOf(elsewhere, request)
          .andExpect(status().isForbidden())
          .andExpect(matchesContract())
          .andExpect(jsonPath("$.code").value("LOCATION_NOT_ASSIGNED"));
    }
    assertThat(auditActions(id)).containsExactly("LOCATION_CREATED");
  }

  @Test
  void list_showsManagersTheirOwnLocations_andOwnersEveryLocation() throws Exception {
    String mine = create("main");
    create("uptown");

    asManagerOf(mine, get(ADMIN))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.content.length()").value(1))
        .andExpect(jsonPath("$.content[0].id").value(mine))
        .andExpect(jsonPath("$.page.totalElements").value(1));
    as("MANAGER", get(ADMIN)).andExpect(status().isOk()).andExpect(jsonPath("$.content").isEmpty());
    as("OWNER", get(ADMIN))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content.length()").value(2));
  }

  @Test
  void get_locationOfAnotherRestaurant_isNotFound() throws Exception {
    String id = create("main");
    tenant = tenants.save(new Tenant("adm-%s".formatted(UUID.randomUUID()), "Other restaurant"));

    as("OWNER", get("%s/%s".formatted(ADMIN, id))).andExpect(status().isNotFound());
  }

  private void allDayEveryDay(String id) throws Exception {
    String windows =
        Arrays.stream(DayOfWeek.values())
            .map(day ->
                "{\"day\": \"%s\", \"opensAt\": \"00:00:00\", \"closesAt\": \"00:00:00\"}"
                    .formatted(day))
            .collect(Collectors.joining(","));
    as(
            "OWNER",
            put("%s/%s/hours".formatted(ADMIN, id))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content("{\"windows\": [%s]}".formatted(windows)))
        .andExpect(status().isOk());
  }

  private String create(String slug) throws Exception {
    MvcResult result =
        as("OWNER", post(ADMIN).content(newLocation(slug)))
            .andExpect(status().isCreated())
            .andReturn();
    return json.readTree(result.getResponse().getContentAsString()).get("id").asString();
  }

  /** A caller in no location: owners act at every one, a manager here at none (BR-007). */
  private ResultActions as(String role, MockHttpServletRequestBuilder request) throws Exception {
    return perform(role, UUID.randomUUID(), request);
  }

  /** A manager who works at the location. */
  private ResultActions asManagerOf(String locationId, MockHttpServletRequestBuilder request)
      throws Exception {
    UUID userId =
        TestStaff.assignedTo(
            JdbcClient.create(dataSource), tenant.getId(), UUID.fromString(locationId));
    return perform("MANAGER", userId, request);
  }

  private ResultActions perform(String role, UUID userId, MockHttpServletRequestBuilder request)
      throws Exception {
    TokenAudience audience = "CUSTOMER".equals(role) ? TokenAudience.CUSTOMER : TokenAudience.STAFF;
    String token =
        tokens.issueForTenant(audience, userId, tenant.getId(), List.of(role), true).value();
    return mvc.perform(
        request
            .header("X-Tenant", tenant.getSlug())
            .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token))
            .contentType(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  private List<String> auditActions(String locationId) {
    return JdbcClient.create(dataSource)
        .sql(
            """
            select action from audit_events where target_type = 'location' and target_id = :id
            order by created_at, id
            """)
        .param("id", locationId)
        .query(String.class)
        .list();
  }

  private static final String NEW_LOCATION =
      """
      {"slug": "%s", "name": "Main Street",
       "address": {"line1": "1 Main St", "city": "New York", "region": "NY",
                   "postalCode": "10001", "countryCode": "US"},
       "phone": "+12125550123", "timeZone": "America/New_York", "currency": "USD",
       "orderPrefix": "MS-"}
      """;

  private static String newLocation(String slug) {
    return NEW_LOCATION.formatted(slug);
  }

  private static final String DETAILS =
      """
      {"name": "Uptown", "description": "Since 1999",
       "address": {"line1": "200 W 79th St", "city": "New York", "region": "NY",
                   "postalCode": "10024", "countryCode": "US"},
       "phone": "+12125550199", "email": "%s", "timeZone": "America/New_York",
       "taxRate": "0.08875", "restaurantFee": "1.50", "deliveryFee": "4.99",
       "minOrderAmount": "10.00", "preparationMinutes": 25, "lastOrderBufferMinutes": 30,
       "acceptsPickup": true, "acceptsDelivery": true, "acceptingOrders": true,
       "paymentMethods": {"online": true, "cashOnDelivery": false, "cashOnPickup": true},
       "tips": {"enabled": true, "percentages": [12, 18]},
       "socialLinks": {"website": "https://uptown.example.com"},
       "sendOrderEmails": true, "termsOfService": "Be nice."}
      """;

  private static String details() {
    return DETAILS.formatted(TestData.email());
  }
}
