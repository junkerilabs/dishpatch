package dev.manish.dishpatch.platform.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.platform.infrastructure.DnsTxtRecords;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import java.util.List;
import java.util.Locale;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Operators attach, verify and remove tenants' storefront domains (KAN-158). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class PlatformTenantDomainIT {

  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;

  @MockitoBean private DnsTxtRecords dns;

  private String operatorToken;
  private String tenantId;
  private String slug;

  @BeforeEach
  void setUp() throws Exception {
    operatorToken = tokens.issueForOperator(UUID.randomUUID(), List.of("OPERATOR")).value();
    slug = "d-" + UUID.randomUUID().toString().substring(0, 12);
    tenantId =
        read(asOperator(
                    post(PlatformTenantController.PATH)
                        .content("{\"slug\": \"" + slug + "\", \"name\": \"Pasta Palace\"}"))
                .andExpect(status().isCreated()))
            .get("id")
            .asString();
  }

  @Test
  void addThenVerify_routesTheHostOnlyOnceVerified() throws Exception {
    String host = slug + ".example.com";
    JsonNode added =
        read(
            asOperator(post(domains()).content(domain(" " + host.toUpperCase(Locale.ROOT) + ". ")))
                .andExpect(status().isCreated())
                .andExpect(matchesContract())
                .andExpect(header().exists(HttpHeaders.LOCATION))
                .andExpect(jsonPath("$.domain").value(host))
                .andExpect(jsonPath("$.verified").value(false))
                .andExpect(jsonPath("$.verificationRecord.type").value("TXT"))
                .andExpect(
                    jsonPath("$.verificationRecord.name")
                        .value("_dishpatch-verification." + host)));
    String id = added.get("id").asString();
    String recordName = added.get("verificationRecord").get("name").asString();
    String recordValue = added.get("verificationRecord").get("value").asString();
    storefront(host).andExpect(status().isBadRequest());

    given(dns.lookUp(recordName)).willReturn(List.of("v=spf1 -all"));
    asOperator(post(domains() + "/" + id + "/verification"))
        .andExpect(status().isUnprocessableContent())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("TENANT_DOMAIN_NOT_VERIFIED"));

    given(dns.lookUp(recordName)).willReturn(List.of("v=spf1 -all", recordValue));
    asOperator(post(domains() + "/" + id + "/verification"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.verified").value(true))
        .andExpect(jsonPath("$.verifiedAt").isNotEmpty());
    asOperator(post(domains() + "/" + id + "/verification")).andExpect(status().isOk());

    storefront(host).andExpect(status().isOk());
    asOperator(get(domains()))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$[0].domain").value(host))
        .andExpect(jsonPath("$[0].verified").value(true));
    assertThat(platformActions(id))
        .containsExactly("TENANT_DOMAIN_ADDED", "TENANT_DOMAIN_VERIFIED");
  }

  @Test
  void remove_stopsRoutingAtOnce() throws Exception {
    String host = slug + ".example.com";
    JsonNode added = read(asOperator(post(domains()).content(domain(host))));
    String id = added.get("id").asString();
    given(dns.lookUp(added.get("verificationRecord").get("name").asString()))
        .willReturn(List.of(added.get("verificationRecord").get("value").asString()));
    asOperator(post(domains() + "/" + id + "/verification")).andExpect(status().isOk());

    asOperator(delete(domains() + "/" + id)).andExpect(status().isNoContent());

    storefront(host).andExpect(status().isBadRequest());
    asOperator(delete(domains() + "/" + id)).andExpect(status().isNotFound());
    assertThat(platformActions(id))
        .containsExactly("TENANT_DOMAIN_ADDED", "TENANT_DOMAIN_VERIFIED", "TENANT_DOMAIN_REMOVED");
  }

  @Test
  void add_internationalName_isStoredInAsciiForm() throws Exception {
    asOperator(post(domains()).content(domain("café-" + slug + ".example")))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.domain").value(startsWith("xn--caf-")));
  }

  @Test
  void add_takenOrInvalidName_isRefused() throws Exception {
    String host = slug + ".example.com";
    asOperator(post(domains()).content(domain(host))).andExpect(status().isCreated());

    asOperator(post(domains()).content(domain(host.toUpperCase(Locale.ROOT))))
        .andExpect(status().isConflict())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("TENANT_DOMAIN_TAKEN"));
    asOperator(post(domains()).content(domain("localhost")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("TENANT_DOMAIN_INVALID"));
    asOperator(post(domains()).content(domain(" ")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void add_pastTheLimit_isConflict() throws Exception {
    JdbcClient jdbc = JdbcClient.create(dataSource);
    for (int i = 0; i < 20; i++) {
      jdbc.sql(
              "insert into tenant_domains (id, tenant_id, domain, verification_token)"
                  + " values (gen_random_uuid(), ?, ?, '0123456789abcdef0123456789abcdef')")
          .params(UUID.fromString(tenantId), "d" + i + "." + slug + ".example.com")
          .update();
    }

    asOperator(post(domains()).content(domain(slug + ".example.com")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("TENANT_DOMAIN_LIMIT_REACHED"));
  }

  @Test
  void unknownTenantOrDomain_isNotFound() throws Exception {
    String other = PlatformTenantController.PATH + "/" + UUID.randomUUID() + "/domains";
    asOperator(get(other)).andExpect(status().isNotFound());
    asOperator(post(other).content(domain(slug + ".example.com"))).andExpect(status().isNotFound());
    asOperator(post(domains() + "/" + UUID.randomUUID() + "/verification"))
        .andExpect(status().isNotFound());
  }

  @Test
  void verify_dnsUnavailable_isServiceUnavailable() throws Exception {
    JsonNode added = read(asOperator(post(domains()).content(domain(slug + ".example.com"))));
    given(dns.lookUp(added.get("verificationRecord").get("name").asString()))
        .willThrow(new DomainException(PlatformErrorCode.SERVICE_UNAVAILABLE, "DNS down"));

    asOperator(post(domains() + "/" + added.get("id").asString() + "/verification"))
        .andExpect(status().isServiceUnavailable());
  }

  private String domains() {
    return PlatformTenantController.PATH + "/" + tenantId + "/domains";
  }

  private JsonNode read(ResultActions response) throws Exception {
    return json.readTree(response.andReturn().getResponse().getContentAsString());
  }

  private ResultActions asOperator(MockHttpServletRequestBuilder request) throws Exception {
    return mvc.perform(
        request
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + operatorToken)
            .contentType(MediaType.APPLICATION_JSON));
  }

  private ResultActions storefront(String host) throws Exception {
    return mvc.perform(get("http://" + host + "/api/v1/client-config"));
  }

  private List<String> platformActions(String domainId) {
    return JdbcClient.create(dataSource)
        .sql(
            "select action from platform_audit_events where target_type = 'tenant_domain'"
                + " and target_id = ? order by created_at")
        .param(domainId)
        .query(String.class)
        .list();
  }

  private static String domain(String name) {
    return "{\"domain\": \"" + name + "\"}";
  }
}
