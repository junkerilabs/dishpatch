package dev.manish.dishpatch.platform.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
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
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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

/** The custom scripts operators keep on a restaurant's website (KAN-346, KAN-347). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class SiteScriptsIT {

  private static final String SCRIPT =
      """
      {"name": "Meta Pixel", "purpose": "Counts visits from our ads",
       "code": "<script src='https://pixel.example.com/p.js'></script>",
       "orderCode": "<img src='https://count.example.com/order.gif'>",
       "placement": "HEAD", "pages": ["MENU", "HOME", "MENU"],
       "extraSources": ["https://*.example.org"], "enabled": true,
       "reason": "The owner asked for it"}
      """;

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenants;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;

  private Tenant tenant;

  @BeforeEach
  void setUp() {
    tenant = tenants.save(new Tenant("scripts-%s".formatted(UUID.randomUUID()), "Momo House"));
  }

  @Test
  void aScript_isAdded_changed_switchedOff_andRemoved() throws Exception {
    withRecentCode(post(scripts("")), "0", SCRIPT)
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.scripts[0].pages", contains("HOME", "MENU")))
        .andExpect(
            jsonPath(
                "$.scripts[0].sources",
                contains(
                    "https://*.example.org",
                    "https://count.example.com",
                    "https://pixel.example.com")));
    String one = "/%s".formatted(onlyScript());

    withRecentCode(put(scripts(one)), "1", SCRIPT.replace("p.js", "p2.js"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(
            jsonPath("$.scripts[0].code")
                .value("<script src='https://pixel.example.com/p2.js'></script>"));
    withoutRecentCode(post(scripts("%s/disable".formatted(one))), "2", "")
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.scripts[0].enabled").value(false));
    withoutRecentCode(delete(scripts(one)), "3", "")
        .andExpect(status().isNoContent())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"4\""));
    operator(get(scripts(""))).andExpect(jsonPath("$.scripts").isEmpty());
    assertThat(activity())
        .extracting(entry -> entry.get("action"))
        .containsExactly(
            "SITE_SCRIPT_ADDED",
            "SITE_SCRIPT_CHANGED",
            "SITE_SCRIPT_SWITCHED_OFF",
            "SITE_SCRIPT_REMOVED");
  }

  @Test
  void aSavedScript_staysReadableFromItsActivityEntry_afterItIsRemoved() throws Exception {
    withRecentCode(post(scripts("")), "0", SCRIPT).andExpect(status().isOk());
    withoutRecentCode(delete(scripts("/%s".formatted(onlyScript()))), "1", "")
        .andExpect(status().isNoContent());

    Map<String, Object> added = activity().getFirst();
    assertThat(added.get("detail"))
        .asString()
        .startsWith("Script: Meta Pixel; Reason: The owner asked for it; ")
        .doesNotContain("pixel.example.com");
    String saved = added.get("target_id").toString();
    operator(get(revision(saved)))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.reason").value("The owner asked for it"))
        .andExpect(
            jsonPath("$.script.code")
                .value("<script src='https://pixel.example.com/p.js'></script>"));

    tenant = tenants.save(new Tenant("scripts-%s".formatted(UUID.randomUUID()), "Curry House"));
    operator(get(revision(saved)))
        .andExpect(status().isNotFound())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("SITE_SCRIPT_NOT_FOUND"));
  }

  @Test
  void theStorefront_getsOnlyWhatIsOnForThePage_andTheOrderCodeOnItsOwn() throws Exception {
    withRecentCode(post(scripts("")), "0", SCRIPT).andExpect(status().isOk());
    withRecentCode(post(scripts("")), "1", SCRIPT.replace("true", "false"))
        .andExpect(status().isOk());

    String etag =
        visitor("/scripts?page=HOME")
            .andExpect(status().isOk())
            .andExpect(matchesContract())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "max-age=60, public"))
            .andExpect(header().stringValues(HttpHeaders.VARY, hasItem("X-Tenant")))
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].placement").value("HEAD"))
            .andExpect(
                jsonPath("$[0].code")
                    .value("<script src='https://pixel.example.com/p.js'></script>"))
            .andExpect(jsonPath("$[0].sources.length()").value(3))
            .andExpect(jsonPath("$[0].orderCode").doesNotExist())
            .andExpect(jsonPath("$[0].name").doesNotExist())
            .andReturn()
            .getResponse()
            .getHeader(HttpHeaders.ETAG);
    assertThat(etag).isNotNull();
    visitor("/scripts?page=CART").andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
    visitor("/order-scripts")
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].code").value("<img src='https://count.example.com/order.gif'>"));

    tenant = tenants.save(new Tenant("scripts-%s".formatted(UUID.randomUUID()), "Curry House"));
    visitor("/scripts?page=HOME").andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
    visitor("/order-scripts").andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "?page=CHECKOUT",
        "?page=PAYMENT",
        "?page=SIGN_IN",
        "?page=ACCOUNT",
        "?page=ORDER",
        "?page=ADMIN",
        "?page=",
        ""
      })
  void aPageThatMayHaveNoScripts_isRefused(String query) throws Exception {
    visitor("/scripts%s".formatted(query)).andExpect(status().isBadRequest());
  }

  @Test
  void theRestaurant_seesEachScriptsNamePurposeAndWhetherItIsOn_withoutItsCode() throws Exception {
    withRecentCode(post(scripts("")), "0", SCRIPT).andExpect(status().isOk());

    staff("MANAGER")
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$[0].name").value("Meta Pixel"))
        .andExpect(jsonPath("$[0].purpose").value("Counts visits from our ads"))
        .andExpect(jsonPath("$[0].enabled").value(true))
        .andExpect(jsonPath("$[0].code").doesNotExist())
        .andExpect(jsonPath("$[0].orderCode").doesNotExist());
    staff("STAFF").andExpect(status().isForbidden());
  }

  @Test
  void addingOrChanging_withoutRecentCode_isRefused() throws Exception {
    withoutRecentCode(post(scripts("")), "0", SCRIPT)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("STEP_UP_REQUIRED"));
    withRecentCode(post(scripts("")), "0", SCRIPT).andExpect(status().isOk());

    withoutRecentCode(put(scripts("/%s".formatted(onlyScript()))), "1", SCRIPT)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("STEP_UP_REQUIRED"));
  }

  @Test
  void aScriptThatIsNotThere_orAnOldVersion_isRefused() throws Exception {
    String nowhere = "/%s".formatted(UUID.randomUUID());
    withRecentCode(put(scripts(nowhere)), "0", SCRIPT)
        .andExpect(status().isNotFound())
        .andExpect(matchesContract());
    withoutRecentCode(post(scripts("%s/disable".formatted(nowhere))), "0", "")
        .andExpect(status().isNotFound())
        .andExpect(matchesContract());
    withoutRecentCode(delete(scripts(nowhere)), "0", "")
        .andExpect(status().isNotFound())
        .andExpect(matchesContract());
    withRecentCode(post(scripts("")), "7", SCRIPT)
        .andExpect(status().isPreconditionFailed())
        .andExpect(matchesContract());
    assertThat(activity()).isEmpty();
  }

  @ParameterizedTest
  @CsvSource(
      quoteCharacter = '`',
      textBlock =
          """
          `["MENU", "HOME", "MENU"]`, `["CHECKOUT"]`, pages[0]
          `["MENU", "HOME", "MENU"]`, `[]`, pages
          `The owner asked for it`, ` `, reason
          `https://*.example.org`, `http://plain.example.org`, extraSources[0]
          `https://*.example.org`, `https://a.example.org; script-src *`, extraSources[0]
          `https://*.example.org`, `https://*`, extraSources[0]
          `"HEAD"`, `"BEFORE_PAYMENT"`, placement
          """)
  void aScriptThatDoesNotFit_isRefusedWithTheFieldNamed(String part, String wrong, String field)
      throws Exception {
    withRecentCode(post(scripts("")), "0", SCRIPT.replace(part, wrong))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.errors[0].field").value(field));
  }

  private ResultActions visitor(String path) throws Exception {
    return mvc.perform(
        get("%s%s".formatted(SiteDesignController.PATH, path))
            .header("X-Tenant", tenant.getSlug()));
  }

  private ResultActions staff(String role) throws Exception {
    return send(
        get(AdminSiteScriptController.PATH).header("X-Tenant", tenant.getSlug()),
        tokens
            .issueForTenant(
                TokenAudience.STAFF, UUID.randomUUID(), tenant.getId(), List.of(role), true)
            .value());
  }

  private String onlyScript() throws Exception {
    return json.readTree(
            operator(get(scripts("")))
                .andExpect(status().isOk())
                .andExpect(matchesContract())
                .andReturn()
                .getResponse()
                .getContentAsString())
        .get("scripts")
        .get(0)
        .get("id")
        .asString();
  }

  private String scripts(String path) {
    return "/api/v1/platform/tenants/%s/site-design/scripts%s".formatted(tenant.getId(), path);
  }

  private String revision(String id) {
    return "/api/v1/platform/tenants/%s/site-design/script-revisions/%s"
        .formatted(tenant.getId(), id);
  }

  private ResultActions withRecentCode(
      MockHttpServletRequestBuilder request, String version, String body) throws Exception {
    return change(request, version, body, Instant.now());
  }

  private ResultActions withoutRecentCode(
      MockHttpServletRequestBuilder request, String version, String body) throws Exception {
    return change(request, version, body, Instant.now().minusSeconds(600));
  }

  private ResultActions change(
      MockHttpServletRequestBuilder request, String version, String body, Instant codeEnteredAt)
      throws Exception {
    return send(
        request.header(HttpHeaders.IF_MATCH, "\"%s\"".formatted(version)).content(body),
        tokens
            .issueForOperator(
                UUID.randomUUID(), List.of("OPERATOR", "OPERATOR_ADMIN"), codeEnteredAt)
            .value());
  }

  private ResultActions operator(MockHttpServletRequestBuilder request) throws Exception {
    return send(request, tokens.issueForOperator(UUID.randomUUID(), List.of("OPERATOR")).value());
  }

  private ResultActions send(MockHttpServletRequestBuilder request, String token) throws Exception {
    return mvc.perform(
        request
            .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token))
            .contentType(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  /** The tenant's activity entries about scripts, oldest first. */
  private List<Map<String, Object>> activity() {
    return JdbcClient.create(dataSource)
        .sql(
            """
            select action, detail, target_id from audit_events
            where target_type like 'site_script%' and tenant_id = :tenant
            order by created_at, id
            """)
        .param("tenant", tenant.getId())
        .query()
        .listOfRows();
  }
}
