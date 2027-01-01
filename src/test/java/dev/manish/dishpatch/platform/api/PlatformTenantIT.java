package dev.manish.dishpatch.platform.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import java.util.List;
import java.util.UUID;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/** Operators manage tenants through the whole filter chain against Postgres (KAN-156). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class PlatformTenantIT {

  private static final String TENANTS = PlatformTenantController.PATH;

  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;

  private String operatorToken;
  private UUID operatorId;

  @BeforeEach
  void signInOperator() {
    operatorId = UUID.randomUUID();
    operatorToken =
        tokens.issueForOperator(operatorId, List.of("OPERATOR", "OPERATOR_ADMIN")).value();
  }

  @Test
  void create_opensAnActiveTenantThatServesRequests() throws Exception {
    String slug = slug();

    String id =
        id(
            asOperator(post(TENANTS).content(tenant(slug, " Pasta Palace ")))
                .andExpect(status().isCreated())
                .andExpect(matchesContract())
                .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
                .andExpect(jsonPath("$.name").value("Pasta Palace"))
                .andExpect(jsonPath("$.status").value("ACTIVE")));

    asOperator(post(TENANTS).content(tenant(slug, "Again")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("TENANT_SLUG_TAKEN"));
    asOperator(post(TENANTS).content(tenant("Bad Slug", "Bad"))).andExpect(status().isBadRequest());
    asOperator(get("%s/%s".formatted(TENANTS, id)))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.slug").value(slug));
    storefront(slug).andExpect(status().isOk());
    assertThat(platformActions(id)).containsExactly("TENANT_CREATED");
  }

  @Test
  void list_filtersByStatusAndText() throws Exception {
    String marker = UUID.randomUUID().toString().substring(0, 8);
    String active = create(slug(), "Alpha %s".formatted(marker));
    String suspended = create(slug(), "Beta %s".formatted(marker));
    asOperator(
            post("%s/%s/suspend".formatted(TENANTS, suspended))
                .header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isOk());

    asOperator(get(TENANTS).param("q", marker.toUpperCase()).param("sort", "name,desc"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.page.totalElements").value(2))
        .andExpect(jsonPath("$.content[0].id").value(suspended));
    asOperator(get(TENANTS).param("q", marker).param("status", "ACTIVE"))
        .andExpect(jsonPath("$.page.totalElements").value(1))
        .andExpect(jsonPath("$.content[0].id").value(active));
    asOperator(get(TENANTS).param("sort", "status")).andExpect(status().isBadRequest());
  }

  @Test
  void suspendReactivateAndArchive_takeEffectOnTheNextRequest() throws Exception {
    String slug = slug();
    String id = create(slug, "Lifecycle");

    asOperator(post("%s/%s/suspend".formatted(TENANTS, id)).header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.status").value("SUSPENDED"));
    storefront(slug)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("TENANT_SUSPENDED"));

    asOperator(
            post("%s/%s/reactivate".formatted(TENANTS, id)).header(HttpHeaders.IF_MATCH, "\"1\""))
        .andExpect(status().isOk());
    storefront(slug).andExpect(status().isOk());

    asOperator(post("%s/%s/archive".formatted(TENANTS, id)).header(HttpHeaders.IF_MATCH, "\"2\""))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("ARCHIVED"));
    storefront(slug)
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("TENANT_NOT_FOUND"));
    asOperator(post("%s/%s/suspend".formatted(TENANTS, id)).header(HttpHeaders.IF_MATCH, "\"3\""))
        .andExpect(status().isConflict())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("TENANT_STATUS_CONFLICT"));
    assertThat(platformActions(id))
        .containsExactly(
            "TENANT_CREATED", "TENANT_SUSPENDED", "TENANT_REACTIVATED", "TENANT_ARCHIVED");
  }

  @Test
  void archivedTenant_isReadOnlyForOperatorsUntilReactivated() throws Exception {
    String id = create(slug(), "Closed for good");
    String tenant = "%s/%s".formatted(TENANTS, id);
    asOperator(post("%s/archive".formatted(tenant)).header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isOk());

    asOperator(put(tenant).header(HttpHeaders.IF_MATCH, "\"1\"").content("{\"name\": \"Renamed\"}"))
        .andExpect(status().isConflict())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("TENANT_ARCHIVED"));
    asOperator(
            put("%s/branding".formatted(tenant))
                .header(HttpHeaders.IF_MATCH, "\"1\"")
                .content("{\"brandColor\": \"#C0392B\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("TENANT_ARCHIVED"));
    asOperator(post("%s/locations".formatted(tenant)).content("{}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("TENANT_ARCHIVED"));
    asOperator(
            post("%s/members/invitations".formatted(tenant))
                .content(
                    "{\"email\": \"%s\", \"name\": \"New\", \"role\": \"OWNER\"}"
                        .formatted(TestData.email())))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("TENANT_ARCHIVED"));
    asOperator(get(tenant))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.name").value("Closed for good"));
    asOperator(get("%s/locations".formatted(tenant))).andExpect(status().isOk());
    asOperator(put("%s/not-an-id/branding".formatted(TENANTS)).content("{}"))
        .andExpect(status().isBadRequest());

    asOperator(post("%s/reactivate".formatted(tenant)).header(HttpHeaders.IF_MATCH, "\"1\""))
        .andExpect(status().isOk());
    asOperator(put(tenant).header(HttpHeaders.IF_MATCH, "\"2\"").content("{\"name\": \"Renamed\"}"))
        .andExpect(status().isOk());
  }

  @Test
  void rename_needsTheCurrentVersion() throws Exception {
    String id = create(slug(), "Old name");

    asOperator(put("%s/%s".formatted(TENANTS, id)).content("{\"name\": \"New name\"}"))
        .andExpect(status().isPreconditionRequired());
    asOperator(
            put("%s/%s".formatted(TENANTS, id))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content("{\"name\": \"New name\"}"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.name").value("New name"));
    asOperator(
            put("%s/%s".formatted(TENANTS, id))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content("{\"name\": \"Stale\"}"))
        .andExpect(status().isPreconditionFailed());
    asOperator(get("%s/%s".formatted(TENANTS, UUID.randomUUID()))).andExpect(status().isNotFound());
    assertThat(platformActions(id)).contains("TENANT_RENAMED");
  }

  @Test
  void branding_changeLandsInTheTenantsOwnLogAsTheOperators() throws Exception {
    String id = create(slug(), "Branded");

    asOperator(
            put("%s/%s/branding".formatted(TENANTS, id))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content("{\"brandColor\": \"#C0392B\"}"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.brandColor").value("#c0392b"));
    asOperator(get("%s/%s/branding".formatted(TENANTS, id)))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.brandColor").value("#c0392b"));

    assertThat(
            JdbcClient.create(dataSource)
                .sql(
                    """
                    select actor_type || ':' || actor_id from audit_events
                    where tenant_id = ? and action = 'TENANT_BRANDING_CHANGED'
                    """)
                .param(UUID.fromString(id))
                .query(String.class)
                .list())
        .containsExactly("OPERATOR:%s".formatted(operatorId));
  }

  @Test
  void customerApp_isSetByAnOperator_andReachesTheWebsiteAtOnce() throws Exception {
    String slug = slug();
    String path = "%s/%s/customer-app".formatted(TENANTS, create(slug, "With an app"));
    String certificate = "AB:".repeat(31).concat("CD");
    String storeId = storeId();
    asOperator(get(path))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.storeId").doesNotExist());

    // The id comes first, before any store has the app, and the website has nothing to say yet.
    changeApp(path, 0, "{\"storeId\": \"%s\"}".formatted(storeId))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.storeId").value(storeId));
    storefront(slug).andExpect(status().isOk()).andExpect(jsonPath("$.app").doesNotExist());

    changeApp(
            path,
            1,
            """
            {"storeId": "%s", "appleTeamId": "AB12CD34EF", "androidCertificates": ["%s"],
             "playStoreUrl": "https://play.google.com/store/apps/details?id=momo"}
            """
                .formatted(storeId, certificate))
        .andExpect(status().isOk())
        .andExpect(matchesContract());
    storefront(slug)
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.app.iosAppId").value("AB12CD34EF." + storeId))
        .andExpect(jsonPath("$.app.androidPackage").value(storeId))
        .andExpect(jsonPath("$.app.androidCertificates[0]").value(certificate))
        .andExpect(jsonPath("$.app.appStoreUrl").doesNotExist())
        .andExpect(jsonPath("$.app.oldestVersion").doesNotExist());
  }

  @Test
  void customerApp_keepsItsIdForGood_andSharesItWithNoOtherRestaurant() throws Exception {
    String path = "%s/%s/customer-app".formatted(TENANTS, create(slug(), "First"));
    String storeId = storeId();
    changeApp(path, 0, "{\"storeId\": \"%s\"}".formatted(storeId)).andExpect(status().isOk());

    for (String other : List.of("{\"storeId\": \"%s\"}".formatted(storeId()), "{}")) {
      changeApp(path, 1, other)
          .andExpect(status().isConflict())
          .andExpect(matchesContract())
          .andExpect(jsonPath("$.code").value("TENANT_APP_ID_FIXED"));
    }
    asOperator(get(path)).andExpect(jsonPath("$.storeId").value(storeId));

    String second = "%s/%s/customer-app".formatted(TENANTS, create(slug(), "Second"));
    changeApp(second, 0, "{\"storeId\": \"%s\"}".formatted(storeId))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("TENANT_APP_ID_TAKEN"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"storeId\": \"momohouse\"}",
        "{\"storeId\": \"com.momo-house.app\"}",
        "{\"storeId\": \"com.7spice.app\"}",
        "{\"storeId\": \"com.Momohouse.app\"}",
        "{\"storeId\": \"com.momo.app\", \"appleTeamId\": \"AB12\"}",
        "{\"storeId\": \"com.momo.app\", \"androidCertificates\": [\"AB:CD\"]}",
        "{\"storeId\": \"com.momo.app\", \"appStoreUrl\": \"https://example.com/app\"}",
        "{\"storeId\": \"com.momo.app\", \"playStoreUrl\": \"http://play.google.com/store\"}",
        "{\"appleTeamId\": \"AB12CD34EF\"}"
      })
  void customerApp_refusesWhatNoStoreTakes(String wrong) throws Exception {
    String path = "%s/%s/customer-app".formatted(TENANTS, create(slug(), "Wrong"));
    changeApp(path, 0, wrong)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  private ResultActions changeApp(String path, int version, String app) throws Exception {
    return asOperator(
        put(path).header(HttpHeaders.IF_MATCH, "\"%d\"".formatted(version)).content(app));
  }

  private static String storeId() {
    return "com.t%s.app".formatted(UUID.randomUUID().toString().replace("-", ""));
  }

  private String create(String slug, String name) throws Exception {
    return id(
        asOperator(post(TENANTS).content(tenant(slug, name))).andExpect(status().isCreated()));
  }

  private String id(ResultActions response) throws Exception {
    return json.readTree(response.andReturn().getResponse().getContentAsString())
        .get("id")
        .asString();
  }

  private ResultActions asOperator(MockHttpServletRequestBuilder request) throws Exception {
    return mvc.perform(
        request
            .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(operatorToken))
            .contentType(MediaType.APPLICATION_JSON));
  }

  private ResultActions storefront(String slug) throws Exception {
    return mvc.perform(get("/api/v1/client-config").header("X-Tenant", slug));
  }

  private List<String> platformActions(String tenantId) {
    return JdbcClient.create(dataSource)
        .sql(
            """
            select action from platform_audit_events where target_type = 'tenant'
            and target_id = ? order by created_at
            """)
        .param(tenantId)
        .query(String.class)
        .list();
  }

  private static String slug() {
    return "t-%s".formatted(UUID.randomUUID().toString().substring(0, 12));
  }

  private static String tenant(String slug, String name) {
    return "{\"slug\": \"%s\", \"name\": \"%s\"}".formatted(slug, name);
  }
}
