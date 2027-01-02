package dev.manish.dishpatch.platform.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.willReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.platform.application.TenantDomains;
import dev.manish.dishpatch.platform.infrastructure.DnsTxtRecords;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.error.PlatformErrorCode;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.web.StorefrontHosts;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.StorefrontDomains;
import dev.manish.dishpatch.support.TestData;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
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
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Operators attach, verify and remove tenants' storefront domains (KAN-158). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class PlatformTenantDomainIT {

  private static final Duration GRACE = Duration.ofDays(7);

  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;
  @Autowired private TenantDomains tenantDomains;
  @Autowired private StorefrontHosts hosts;

  @MockitoBean private DnsTxtRecords dns;

  private String operatorToken;
  private String tenantId;
  private String slug;

  @BeforeEach
  void setUp() throws Exception {
    operatorToken =
        tokens.issueForOperator(UUID.randomUUID(), OperatorRole.ADMIN.tokenRoles()).value();
    slug = "d-%s".formatted(UUID.randomUUID().toString().substring(0, 12));
    tenantId =
        read(asOperator(
                    post(PlatformTenantController.PATH)
                        .content(
                            """
                            {"slug": "%s", "name": "Pasta Palace"}\
                            """
                                .formatted(slug)))
                .andExpect(status().isCreated()))
            .get("id")
            .asString();
  }

  @Test
  void addThenVerify_routesTheHostOnlyOnceVerified() throws Exception {
    String host = "%s.example.com".formatted(slug);
    JsonNode added =
        read(
            asOperator(post(domains()).content(domain(" %s. ".formatted(host.toUpperCase()))))
                .andExpect(status().isCreated())
                .andExpect(matchesContract())
                .andExpect(header().exists(HttpHeaders.LOCATION))
                .andExpect(jsonPath("$.domain").value(host))
                .andExpect(jsonPath("$.verified").value(false))
                .andExpect(jsonPath("$.verificationRecord.type").value("TXT"))
                .andExpect(
                    jsonPath("$.verificationRecord.name")
                        .value("_dishpatch-verification.%s".formatted(host))));
    String id = added.get("id").asString();
    String recordName = added.get("verificationRecord").get("name").asString();
    String recordValue = added.get("verificationRecord").get("value").asString();
    storefront(host).andExpect(status().isBadRequest());

    given(dns.lookUp(recordName)).willReturn(List.of("v=spf1 -all"));
    asOperator(post("%s/%s/verification".formatted(domains(), id)))
        .andExpect(status().isUnprocessableContent())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("TENANT_DOMAIN_NOT_VERIFIED"));

    given(dns.lookUp(recordName))
        .willAnswer(lookup -> {
          // A slow resolver must not hold a database connection.
          assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
          return List.of("v=spf1 -all", recordValue);
        });
    asOperator(post("%s/%s/verification".formatted(domains(), id)))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.verified").value(true))
        .andExpect(jsonPath("$.verifiedAt").isNotEmpty());
    asOperator(post("%s/%s/verification".formatted(domains(), id))).andExpect(status().isOk());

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
  void recordGone_stopsLinksAtOnce_andRoutingAfterTheGracePeriod() throws Exception {
    String host = "%s.example.com".formatted(slug);
    JsonNode added = read(asOperator(post(domains()).content(domain(host))));
    String id = added.get("id").asString();
    String recordName = added.get("verificationRecord").get("name").asString();
    String recordValue = added.get("verificationRecord").get("value").asString();
    given(dns.lookUp(recordName)).willReturn(List.of(recordValue));
    asOperator(post("%s/%s/verification".formatted(domains(), id))).andExpect(status().isOk());

    checkAgain(GRACE);
    assertThat(hosts.primaryHost(UUID.fromString(tenantId))).contains(host);

    given(dns.lookUp(recordName))
        .willThrow(new DomainException(PlatformErrorCode.SERVICE_UNAVAILABLE, "DNS down"));
    checkAgain(GRACE);
    assertThat(hosts.primaryHost(UUID.fromString(tenantId))).contains(host);

    willReturn(List.of("v=spf1 -all")).given(dns).lookUp(recordName);
    checkAgain(GRACE);
    checkAgain(GRACE);
    assertThat(hosts.primaryHost(UUID.fromString(tenantId))).isEmpty();
    storefront(host).andExpect(status().isOk());
    asOperator(get(domains()))
        .andExpect(matchesContract())
        .andExpect(jsonPath("$[0].verified").value(true))
        .andExpect(jsonPath("$[0].recordMissingSince").isNotEmpty());

    checkAgain(Duration.ZERO);
    storefront(host).andExpect(status().isBadRequest());
    assertThat(platformActions(id))
        .containsExactly(
            "TENANT_DOMAIN_ADDED",
            "TENANT_DOMAIN_VERIFIED",
            "TENANT_DOMAIN_RECORD_MISSING",
            "TENANT_DOMAIN_UNVERIFIED");

    willReturn(List.of(recordValue)).given(dns).lookUp(recordName);
    asOperator(post("%s/%s/verification".formatted(domains(), id))).andExpect(status().isOk());
    storefront(host).andExpect(status().isOk());
    assertThat(hosts.primaryHost(UUID.fromString(tenantId))).contains(host);
  }

  @Test
  void domainAddedByHand_whoseRecordWasNeverThere_goesOnWorking() throws Exception {
    String host = "%s.example.com".formatted(slug);
    StorefrontDomains.add(
        JdbcClient.create(dataSource), UUID.fromString(tenantId), host, Instant.now());

    checkAgain(Duration.ZERO);
    checkAgain(Duration.ZERO);

    storefront(host).andExpect(status().isOk());
    assertThat(hosts.primaryHost(UUID.fromString(tenantId))).contains(host);
  }

  @Test
  void remove_stopsRoutingAtOnce() throws Exception {
    String host = "%s.example.com".formatted(slug);
    JsonNode added = read(asOperator(post(domains()).content(domain(host))));
    String id = added.get("id").asString();
    given(dns.lookUp(added.get("verificationRecord").get("name").asString()))
        .willReturn(List.of(added.get("verificationRecord").get("value").asString()));
    asOperator(post("%s/%s/verification".formatted(domains(), id))).andExpect(status().isOk());

    asOperator(delete("%s/%s".formatted(domains(), id))).andExpect(status().isNoContent());

    storefront(host).andExpect(status().isBadRequest());
    asOperator(delete("%s/%s".formatted(domains(), id))).andExpect(status().isNotFound());
    assertThat(platformActions(id))
        .containsExactly("TENANT_DOMAIN_ADDED", "TENANT_DOMAIN_VERIFIED", "TENANT_DOMAIN_REMOVED");
  }

  @Test
  void add_internationalName_isStoredInAsciiForm() throws Exception {
    asOperator(post(domains()).content(domain("café-%s.example".formatted(slug))))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.domain").value(startsWith("xn--caf-")));
  }

  @Test
  void add_takenOrInvalidName_isRefused() throws Exception {
    String host = "%s.example.com".formatted(slug);
    asOperator(post(domains()).content(domain(host))).andExpect(status().isCreated());

    asOperator(post(domains()).content(domain(host.toUpperCase())))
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
              """
              insert into tenant_domains (id, tenant_id, domain, verification_token) \
              values (gen_random_uuid(), ?, ?, ?)\
              """)
          .params(
              UUID.fromString(tenantId), "d%d.%s.example.com".formatted(i, slug), TestData.hex(32))
          .update();
    }

    asOperator(post(domains()).content(domain("%s.example.com".formatted(slug))))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("TENANT_DOMAIN_LIMIT_REACHED"));
  }

  @Test
  void unknownTenantOrDomain_isNotFound() throws Exception {
    String other = "%s/%s/domains".formatted(PlatformTenantController.PATH, UUID.randomUUID());
    asOperator(get(other)).andExpect(status().isNotFound());
    asOperator(post(other).content(domain("%s.example.com".formatted(slug))))
        .andExpect(status().isNotFound());
    asOperator(post("%s/%s/verification".formatted(domains(), UUID.randomUUID())))
        .andExpect(status().isNotFound());
  }

  @Test
  void verify_dnsUnavailable_isServiceUnavailable() throws Exception {
    JsonNode added =
        read(asOperator(post(domains()).content(domain("%s.example.com".formatted(slug)))));
    given(dns.lookUp(added.get("verificationRecord").get("name").asString()))
        .willThrow(new DomainException(PlatformErrorCode.SERVICE_UNAVAILABLE, "DNS down"));

    asOperator(post("%s/%s/verification".formatted(domains(), added.get("id").asString())))
        .andExpect(status().isServiceUnavailable());
  }

  /** On a thread of its own, as the scheduler runs it: with no request around it. */
  private void checkAgain(Duration grace) {
    CompletableFuture.runAsync(() -> tenantDomains.checkAgain(grace)).join();
  }

  private String domains() {
    return "%s/%s/domains".formatted(PlatformTenantController.PATH, tenantId);
  }

  private JsonNode read(ResultActions response) throws Exception {
    return json.readTree(response.andReturn().getResponse().getContentAsString());
  }

  private ResultActions asOperator(MockHttpServletRequestBuilder request) throws Exception {
    return mvc.perform(
        request
            .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(operatorToken))
            .contentType(MediaType.APPLICATION_JSON));
  }

  private ResultActions storefront(String host) throws Exception {
    return mvc.perform(get("http://%s/api/v1/client-config".formatted(host)));
  }

  private List<String> platformActions(String domainId) {
    return JdbcClient.create(dataSource)
        .sql(
            """
            select action from platform_audit_events where target_type = 'tenant_domain' \
            and target_id = ? order by created_at\
            """)
        .param(domainId)
        .query(String.class)
        .list();
  }

  private static String domain(String name) {
    return "{\"domain\": \"%s\"}".formatted(name);
  }
}
