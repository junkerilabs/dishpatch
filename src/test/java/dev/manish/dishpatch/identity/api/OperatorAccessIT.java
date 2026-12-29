package dev.manish.dishpatch.identity.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.identity.domain.Operator;
import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.identity.infrastructure.OperatorRepository;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.support.OperatorSignInFlow;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.PostgresContainerConfiguration.SchemaOwner;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TwoTenants;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * An operator works inside one restaurant for up to an hour (KAN-349): how they get in, that they
 * see that restaurant only, everything that ends it, and what its owner reads about it. Which
 * endpoints they reach is in {@code AuthorizationMatrixIT}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class OperatorAccessIT {

  private static final String TENANTS = "/api/v1/platform/tenants";
  private static final String LOCATIONS = "/api/v1/admin/locations";
  private static final String HANDOVER = "/api/v1/operator-access/handover";
  private static final String REASON = "The owner asked us to check the menu";

  @Autowired private MockMvc mvc;
  @Autowired private JsonMapper json;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private OperatorRepository operators;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private SchemaOwner schemaOwner;

  private final String password = TestData.password();
  private Operator operator;
  private Tenant restaurant;
  private Tenant other;
  private UUID location;
  private UUID othersLocation;

  @BeforeEach
  void openTwoRestaurants() {
    operator = operator(OperatorRole.SUPPORT);
    TwoTenants tenants =
        TwoTenants.create(tenantRepository, "access-%s".formatted(TestData.hex(12)));
    restaurant = tenants.owner();
    other = tenants.other();
    location = TestLocations.insert(schemaOwner.jdbc(), restaurant.getId());
    othersLocation = TestLocations.insert(schemaOwner.jdbc(), other.getId());
  }

  @AfterEach
  void removeOperators() {
    schemaOwner.jdbc().sql("delete from platform_operators").update();
  }

  @Test
  void start_letsTheOperatorIntoThatRestaurantOnly() throws Exception {
    String inside = start(restaurant);

    inside(get(LOCATIONS), restaurant, inside)
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.content.length()").value(1))
        .andExpect(jsonPath("$.content[0].id").value(location.toString()));
    inside(get("%s/%s".formatted(LOCATIONS, location)), restaurant, inside)
        .andExpect(status().isOk());
    // The other restaurant's own row, asked for from inside this one.
    inside(get("%s/%s".formatted(LOCATIONS, othersLocation)), restaurant, inside)
        .andExpect(status().isNotFound());
    // And the same token sent to the other restaurant.
    inside(get("%s/%s".formatted(LOCATIONS, othersLocation)), other, inside)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("TENANT_MISMATCH"));
    inside(delete(OperatorAccessController.PATH), other, inside)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("TENANT_MISMATCH"));
  }

  @Test
  void start_doesNotOpenTheRestOfTheRestaurantOrTheConsole() throws Exception {
    String inside = start(restaurant);

    inside(post("/api/v1/menu/categories").content("{\"name\": \"Drinks\"}"), restaurant, inside)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
    inside(get("%s/%s/integrations".formatted(LOCATIONS, location)), restaurant, inside)
        .andExpect(status().isForbidden());
    inside(get(TENANTS), restaurant, inside).andExpect(status().isUnauthorized());
    // The console's own token opens no restaurant.
    inside(get(LOCATIONS), restaurant, consoleToken(operator, 0))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void start_withoutFreshCodeOrReason_isRefused() throws Exception {
    startWith(restaurant, consoleToken(operator, 6), REASON)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("STEP_UP_REQUIRED"));
    startWith(restaurant, consoleToken(operator, 0), " ")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    assertThat(sessions()).isZero();
  }

  @Test
  void start_restaurantThatIsNotServed_isRefused() throws Exception {
    startWith(UUID.randomUUID(), consoleToken(operator, 0), REASON)
        .andExpect(status().isNotFound());
    setStatus("SUSPENDED");
    startWith(restaurant, consoleToken(operator, 0), REASON)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("TENANT_SUSPENDED"));
    setStatus("ARCHIVED");
    startWith(restaurant, consoleToken(operator, 0), REASON)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("TENANT_ARCHIVED"));
    assertThat(sessions()).isZero();
  }

  @Test
  void start_lastsAnHour() throws Exception {
    Instant before = Instant.now();
    JsonNode started = body(startWith(restaurant, consoleToken(operator, 0), REASON));

    Instant ends = Instant.parse(started.get("expiresAt").asString());
    assertThat(ends)
        .isBetween(before.plus(Duration.ofMinutes(59)), Instant.now().plus(Duration.ofMinutes(60)));
    schemaOwner
        .jdbc()
        .sql(
            """
            update operator_access_sessions set expires_at = now() - interval '1 second'
             where operator_id = ?
            """)
        .param(operator.getId())
        .update();
    assertEnded(restaurant, started.get("accessToken").asString());
  }

  @Test
  void startAgain_endsTheEarlierAccessThereOnly() throws Exception {
    String first = start(restaurant);
    String elsewhere = start(other);

    String second = start(restaurant);

    assertEnded(restaurant, first);
    assertOpen(restaurant, second);
    assertOpen(other, elsewhere);
    assertThat(notes("OPERATOR_ACCESS_ENDED")).containsExactly("Started again");
  }

  @Test
  void leave_endsTheAccess() throws Exception {
    String inside = start(restaurant);
    String elsewhere = start(other);

    inside(delete(OperatorAccessController.PATH), restaurant, inside)
        .andExpect(status().isNoContent());

    assertEnded(restaurant, inside);
    assertOpen(other, elsewhere);
  }

  @Test
  void signOut_endsTheAccessEverywhere() throws Exception {
    Cookie session =
        new OperatorSignInFlow(mvc, json).signInFirstTime(operator.getEmail(), password);
    String here = start(restaurant);
    String there = start(other);

    mvc.perform(
            post("%s/logout".formatted(OperatorSignInController.AUTH_PATH))
                .cookie(session)
                .with(csrf()))
        .andExpect(status().isNoContent());

    assertEnded(restaurant, here);
    assertEnded(other, there);
    assertThat(notes("OPERATOR_ACCESS_ENDED")).containsExactly("Signed out of the console");
  }

  @Test
  void disabledOperator_isOutAtOnce() throws Exception {
    String inside = start(restaurant);

    asAdministrator(
        post("/api/v1/platform/operators/%s/disable".formatted(operator.getId())).content(""));

    assertEnded(restaurant, inside);
  }

  @Test
  void suspendedRestaurant_staysClosedAfterItComesBack() throws Exception {
    String inside = start(restaurant);
    String path = "%s/%s".formatted(TENANTS, restaurant.getId());

    asAdministrator(post("%s/suspend".formatted(path)).content("{\"reason\": \"x\"}"));
    asAdministrator(post("%s/reactivate".formatted(path)).content(""));

    assertEnded(restaurant, inside);
  }

  @Test
  void archivedRestaurant_endsTheAccess() throws Exception {
    String inside = start(restaurant);
    String path = "%s/%s".formatted(TENANTS, restaurant.getId());

    asAdministrator(post("%s/archive".formatted(path)).content("{\"reason\": \"x\"}"));
    asAdministrator(post("%s/reactivate".formatted(path)).content(""));

    assertEnded(restaurant, inside);
  }

  @Test
  void handover_opensTheAdminOnce_inTheSameAccess() throws Exception {
    operator = operator(OperatorRole.ADMIN);
    String console = start(restaurant);
    String replaced = handover(console);
    String code = handover(console);

    takeOver(restaurant, replaced).andExpect(status().isUnprocessableContent());
    takeOver(other, code)
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("INVALID_HANDOVER_CODE"));
    String admin =
        body(takeOver(restaurant, code).andExpect(status().isOk()).andExpect(matchesContract()))
            .get("accessToken")
            .asString();
    takeOver(restaurant, code).andExpect(status().isUnprocessableContent());

    inside(get(OperatorAccessController.PATH), restaurant, admin)
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.operatorName").value(operator.getName()))
        .andExpect(jsonPath("$.role").value("ADMIN"))
        .andExpect(jsonPath("$.expiresAt").isNotEmpty());
    // Leaving in the admin closes the console's access too.
    inside(delete(OperatorAccessController.PATH), restaurant, admin)
        .andExpect(status().isNoContent());
    assertEnded(restaurant, console);
  }

  @Test
  void handover_oldCode_isRefused() throws Exception {
    operator = operator(OperatorRole.ADMIN);
    String code = handover(start(restaurant));
    schemaOwner
        .jdbc()
        .sql("update operator_access_sessions set handover_expires_at = now() where tenant_id = ?")
        .param(restaurant.getId())
        .update();

    takeOver(restaurant, code).andExpect(status().isUnprocessableContent());
  }

  @Test
  void handover_operatorDisabledOrOutMeanwhile_isRefused() throws Exception {
    operator = operator(OperatorRole.ADMIN);
    String inside = start(restaurant);
    String afterLeaving = handover(inside);
    inside(delete(OperatorAccessController.PATH), restaurant, inside)
        .andExpect(status().isNoContent());
    takeOver(restaurant, afterLeaving).andExpect(status().isUnprocessableContent());

    String afterDisabling = handover(start(restaurant));
    asAdministrator(
        post("/api/v1/platform/operators/%s/disable".formatted(operator.getId())).content(""));
    takeOver(restaurant, afterDisabling).andExpect(status().isUnprocessableContent());
  }

  @ParameterizedTest
  @EnumSource(
      value = OperatorRole.class,
      names = {"SUPPORT", "BILLING"})
  void handover_belowAdministrator_opensTheAdminForThePrintersOnly(OperatorRole role)
      throws Exception {
    operator = operator(role);
    String code = handover(start(restaurant));

    String admin =
        body(takeOver(restaurant, code).andExpect(status().isOk())).get("accessToken").asString();

    inside(get(OperatorAccessController.PATH), restaurant, admin)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.role").value(role.name()));
    inside(get("/api/v1/locations/%s/printers".formatted(location)), restaurant, admin)
        .andExpect(status().isOk());
    // What the admin's other screens read stays an administrator's.
    inside(get("/api/v1/admin/branding"), restaurant, admin).andExpect(status().isForbidden());
    inside(get("/api/v1/loyalty/settings"), restaurant, admin).andExpect(status().isForbidden());
  }

  @Test
  void handover_operatorDemotedMeanwhile_opensOnlyWhatTheirNewRoleMay() throws Exception {
    operator = operator(OperatorRole.ADMIN);
    String code = handover(start(restaurant));
    schemaOwner
        .jdbc()
        .sql("update platform_operators set role = 'SUPPORT' where id = ?")
        .param(operator.getId())
        .update();

    String admin =
        body(takeOver(restaurant, code).andExpect(status().isOk())).get("accessToken").asString();

    inside(get("/api/v1/admin/branding"), restaurant, admin).andExpect(status().isForbidden());
  }

  @Test
  void stepUp_wrongCode_isRefusedAndTheAccessGoesOn() throws Exception {
    new OperatorSignInFlow(mvc, json).signInFirstTime(operator.getEmail(), password);
    String inside = start(restaurant);

    inside(
            post("%s/step-up".formatted(OperatorAccessController.PATH))
                .content("{\"code\": \"000000\"}"),
            restaurant,
            inside)
        .andExpect(status().isUnprocessableContent())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("INVALID_SECOND_FACTOR_CODE"));

    assertOpen(restaurant, inside);
  }

  /** The owner reads who was there, when and why; the console's activity shows the same entry. */
  @Test
  void owner_readsWhoWasThereAndWhy() throws Exception {
    String inside = start(restaurant);
    inside(delete(OperatorAccessController.PATH), restaurant, inside)
        .andExpect(status().isNoContent());

    inside(get("/api/v1/audit-events"), restaurant, ownerToken(restaurant))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.content.length()").value(2))
        .andExpect(jsonPath("$.content[0].action").value("OPERATOR_ACCESS_ENDED"))
        .andExpect(jsonPath("$.content[0].note").value("Left the restaurant"))
        .andExpect(jsonPath("$.content[1].action").value("OPERATOR_ACCESS_STARTED"))
        .andExpect(jsonPath("$.content[1].actorType").value("OPERATOR"))
        .andExpect(jsonPath("$.content[1].actorId").value(operator.getId().toString()))
        .andExpect(jsonPath("$.content[1].operatorName").value(operator.getName()))
        .andExpect(jsonPath("$.content[1].note").value(REASON));
    inside(get("/api/v1/audit-events"), other, ownerToken(other))
        .andExpect(jsonPath("$.content.length()").value(0));

    mvc.perform(
            get("/api/v1/platform/audit-events")
                .param("tenantId", restaurant.getId().toString())
                .param("action", "OPERATOR_ACCESS_STARTED")
                .header(HttpHeaders.AUTHORIZATION, bearer(consoleToken(operator, 0))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content.length()").value(1))
        .andExpect(jsonPath("$.content[0].actorName").value(operator.getName()))
        .andExpect(jsonPath("$.content[0].detail").value(REASON));
  }

  private void assertOpen(Tenant tenant, String token) throws Exception {
    inside(get(LOCATIONS), tenant, token).andExpect(status().isOk());
  }

  private void assertEnded(Tenant tenant, String token) throws Exception {
    inside(get(LOCATIONS), tenant, token)
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("OPERATOR_ACCESS_ENDED"));
  }

  private String start(Tenant tenant) throws Exception {
    return body(startWith(tenant, consoleToken(operator, 0), REASON)
            .andExpect(status().isOk())
            .andExpect(matchesContract()))
        .get("accessToken")
        .asString();
  }

  private ResultActions startWith(Tenant tenant, String token, String reason) throws Exception {
    return startWith(tenant.getId(), token, reason);
  }

  private ResultActions startWith(UUID tenantId, String token, String reason) throws Exception {
    return mvc.perform(
        post("%s/%s/operator-access".formatted(TENANTS, tenantId))
            .header(HttpHeaders.AUTHORIZATION, bearer(token))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"reason\": \"%s\"}".formatted(reason)));
  }

  /** A code that opens the restaurant's admin. */
  private String handover(String inside) throws Exception {
    return body(inside(post(HANDOVER), restaurant, inside)
            .andExpect(status().isOk())
            .andExpect(matchesContract()))
        .get("code")
        .asString();
  }

  /** Opens a restaurant's admin with a code, as its sign-in page does. */
  private ResultActions takeOver(Tenant tenant, String code) throws Exception {
    return mvc.perform(
        post("/api/v1/auth/operator-access")
            .header("X-Tenant", tenant.getSlug())
            .with(csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(Map.of("code", code))));
  }

  /** Calls one of a restaurant's own endpoints. */
  private ResultActions inside(MockHttpServletRequestBuilder request, Tenant tenant, String token)
      throws Exception {
    return mvc.perform(
        request
            .header("X-Tenant", tenant.getSlug())
            .header(HttpHeaders.AUTHORIZATION, bearer(token))
            .contentType(MediaType.APPLICATION_JSON));
  }

  /** Something another operator, an administrator, does in the console. */
  private void asAdministrator(MockHttpServletRequestBuilder request) throws Exception {
    mvc.perform(
            request
                .header(
                    HttpHeaders.AUTHORIZATION,
                    bearer(consoleToken(operator(OperatorRole.ADMIN), 0)))
                .header(HttpHeaders.IF_MATCH, "*")
                .contentType(MediaType.APPLICATION_JSON))
        .andExpect(status().is2xxSuccessful());
  }

  private Operator operator(OperatorRole role) {
    return operators.saveAndFlush(
        new Operator(
            TestData.email(), passwordEncoder.encode(password), TestData.fullName(), role));
  }

  /** A console token of an operator who entered their code the given minutes ago. */
  private String consoleToken(Operator who, long minutesSinceCode) {
    return tokens
        .issueForOperator(
            who.getId(),
            who.getRole().tokenRoles(),
            Instant.now().minus(Duration.ofMinutes(minutesSinceCode)))
        .value();
  }

  private String ownerToken(Tenant tenant) {
    return tokens
        .issueForTenant(
            TokenAudience.STAFF, UUID.randomUUID(), tenant.getId(), List.of("OWNER"), true)
        .value();
  }

  private void setStatus(String status) {
    schemaOwner
        .jdbc()
        .sql("update tenants set status = ? where id = ?")
        .params(status, restaurant.getId())
        .update();
  }

  private long sessions() {
    return schemaOwner
        .jdbc()
        .sql("select count(*) from operator_access_sessions where operator_id = ?")
        .param(operator.getId())
        .query(Long.class)
        .single();
  }

  /** The notes of one action in the restaurant's own log. */
  private List<String> notes(String action) {
    return schemaOwner
        .jdbc()
        .sql("select detail from audit_events where tenant_id = ? and action = ?")
        .params(restaurant.getId(), action)
        .query(String.class)
        .list();
  }

  private JsonNode body(ResultActions result) throws Exception {
    return json.readTree(result.andReturn().getResponse().getContentAsString());
  }

  private static String bearer(String token) {
    return "Bearer %s".formatted(token);
  }
}
