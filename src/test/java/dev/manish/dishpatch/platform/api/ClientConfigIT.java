package dev.manish.dishpatch.platform.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The storefront's client configuration and the branding behind it, against Postgres (KAN-80). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
@TestPropertySource(properties = "dishpatch.security.turnstile.enabled=true")
class ClientConfigIT {

  private static final String MAPS_SERVER_KEY = TestData.secret("AIza", 35);
  private static final String MAPS_BROWSER_KEY = TestData.secret("AIza", 35);
  private static final String TURNSTILE_SECRET = TestData.secret("0x", 38);
  private static final String TURNSTILE_SITE_KEY = TestData.secret("0x", 22);

  @DynamicPropertySource
  static void keys(DynamicPropertyRegistry registry) {
    registry.add("dishpatch.location.maps.server-key", () -> MAPS_SERVER_KEY);
    registry.add("dishpatch.location.maps.browser-key", () -> MAPS_BROWSER_KEY);
    registry.add("dishpatch.security.turnstile.secret-key", () -> TURNSTILE_SECRET);
    registry.add("dishpatch.security.turnstile.site-key", () -> TURNSTILE_SITE_KEY);
  }

  /** Every field the response may hold; anything else could leak a setting. */
  private static final Set<String> ALLOWED_FIELDS =
      Set.of(
          "name",
          "branding",
          "branding.logoUrl",
          "branding.brandColor",
          "legal",
          "legal.termsUrl",
          "legal.privacyUrl",
          "features",
          "features.maps",
          "features.botProtection",
          "features.customerApp",
          "app",
          "app.oldestVersion",
          "app.iosAppId",
          "app.androidPackage",
          "app.androidCertificates",
          "app.appStoreUrl",
          "app.playStoreUrl",
          "publicKeys",
          "publicKeys.mapsBrowserKey",
          "publicKeys.turnstileSiteKey");

  private static final String BRANDING =
      """
      {"logoUrl": "https://cdn.example.com/logo.png", "brandColor": "#C0392B",
       "termsUrl": "https://example.com/terms", "privacyUrl": "https://example.com/privacy"}
      """;

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenants;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;

  private Tenant tenant;

  @BeforeEach
  void setUp() {
    tenant = tenants.save(new Tenant("brand-%s".formatted(UUID.randomUUID()), "Momo House"));
  }

  @Test
  void clientConfig_givesPublicValuesOnly() throws Exception {
    String body =
        clientConfig()
            .andExpect(status().isOk())
            .andExpect(matchesContract())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "max-age=60, public"))
            .andExpect(header().stringValues(HttpHeaders.VARY, hasItem("X-Tenant")))
            .andExpect(jsonPath("$.name").value("Momo House"))
            .andExpect(jsonPath("$.branding.logoUrl").doesNotExist())
            .andExpect(jsonPath("$.features.maps").value(true))
            .andExpect(jsonPath("$.features.botProtection").value(true))
            .andExpect(jsonPath("$.features.customerApp").value(false))
            .andExpect(jsonPath("$.app").doesNotExist())
            .andExpect(jsonPath("$.publicKeys.mapsBrowserKey").value(MAPS_BROWSER_KEY))
            .andExpect(jsonPath("$.publicKeys.turnstileSiteKey").value(TURNSTILE_SITE_KEY))
            .andReturn()
            .getResponse()
            .getContentAsString();

    assertThat(ALLOWED_FIELDS).containsAll(fieldsOf(json.readTree(body), ""));
    assertThat(body).doesNotContain(MAPS_SERVER_KEY, TURNSTILE_SECRET);
  }

  @Test
  void clientConfig_repeatWithItsEtag_isNotModified() throws Exception {
    String etag = clientConfig().andReturn().getResponse().getHeader(HttpHeaders.ETAG);

    mvc.perform(
            get(ClientConfigController.PATH)
                .header("X-Tenant", tenant.getSlug())
                .header(HttpHeaders.IF_NONE_MATCH, etag))
        .andExpect(status().isNotModified());
  }

  @Test
  void owner_changesBranding_andTheCachedConfigShowsItAtOnce() throws Exception {
    clientConfig().andExpect(jsonPath("$.legal.termsUrl").doesNotExist());

    as(
            "OWNER",
            put(BrandingController.PATH).header(HttpHeaders.IF_MATCH, "\"0\"").content(BRANDING))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.brandColor").value("#c0392b"));

    clientConfig()
        .andExpect(jsonPath("$.branding.logoUrl").value("https://cdn.example.com/logo.png"))
        .andExpect(jsonPath("$.branding.brandColor").value("#c0392b"))
        .andExpect(jsonPath("$.legal.termsUrl").value("https://example.com/terms"))
        .andExpect(jsonPath("$.legal.privacyUrl").value("https://example.com/privacy"));
    assertThat(auditActions()).containsExactly("TENANT_BRANDING_CHANGED");
  }

  @Test
  void manager_readsBrandingWithItsVersion() throws Exception {
    as("MANAGER", get(BrandingController.PATH))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
        .andExpect(jsonPath("$.logoUrl").doesNotExist());
  }

  @Test
  void update_missingOrStaleIfMatch_isRefused() throws Exception {
    as("OWNER", put(BrandingController.PATH).content(BRANDING))
        .andExpect(status().isPreconditionRequired());
    as(
            "OWNER",
            put(BrandingController.PATH).header(HttpHeaders.IF_MATCH, "\"7\"").content(BRANDING))
        .andExpect(status().isPreconditionFailed());
  }

  @Test
  void update_insecureLinkOrBadColor_isRefused() throws Exception {
    for (String body :
        List.of(
            "{\"logoUrl\": \"http://cdn.example.com/logo.png\"}",
            "{\"termsUrl\": \"https://\"}",
            "{\"privacyUrl\": \"https://exa mple.com\"}",
            "{\"brandColor\": \"red\"}",
            "{\"logoUrl\": \"https://%s\"}".formatted("a".repeat(2050)))) {
      as("OWNER", put(BrandingController.PATH).header(HttpHeaders.IF_MATCH, "\"0\"").content(body))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }
  }

  @Test
  void update_linkWithoutHost_isRefused() throws Exception {
    as(
            "OWNER",
            put(BrandingController.PATH)
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content("{\"termsUrl\": \"https://:443/terms\"}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void manager_cannotChangeBranding() throws Exception {
    as(
            "MANAGER",
            put(BrandingController.PATH).header(HttpHeaders.IF_MATCH, "\"0\"").content(BRANDING))
        .andExpect(status().isForbidden());
  }

  private ResultActions clientConfig() throws Exception {
    return mvc.perform(get(ClientConfigController.PATH).header("X-Tenant", tenant.getSlug()));
  }

  private ResultActions as(String role, MockHttpServletRequestBuilder request) throws Exception {
    String token =
        tokens
            .issueForTenant(
                TokenAudience.STAFF, UUID.randomUUID(), tenant.getId(), List.of(role), true)
            .value();
    return mvc.perform(
        request
            .header("X-Tenant", tenant.getSlug())
            .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token))
            .contentType(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  private List<String> auditActions() {
    return JdbcClient.create(dataSource)
        .sql(
            """
            select action from audit_events where target_type = 'tenant'
            and target_id = :id order by created_at, id
            """)
        .param("id", tenant.getId().toString())
        .query(String.class)
        .list();
  }

  /** Every field path in a JSON object, such as {@code branding.logoUrl}. */
  private static Set<String> fieldsOf(JsonNode node, String prefix) {
    Set<String> fields = new TreeSet<>();
    List<String> names = new ArrayList<>(node.propertyNames());
    for (String name : names) {
      String path = prefix + name;
      fields.add(path);
      JsonNode child = node.get(name);
      if (child.isObject()) {
        fields.addAll(fieldsOf(child, "%s.".formatted(path)));
      }
    }
    return fields;
  }
}
