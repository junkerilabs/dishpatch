package dev.manish.dishpatch.location.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.identity.domain.OperatorRole;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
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

/** Operators manage a tenant's locations through the tenant's own use cases (KAN-159). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class PlatformLocationIT {

  private static final String NEW_LOCATION =
      """
      {"slug": "%s", "name": "Main Street",
       "address": {"line1": "1 Main St", "city": "New York", "region": "NY",
                   "postalCode": "10001", "countryCode": "US"},
       "phone": "+12125550123", "timeZone": "America/New_York", "currency": "USD",
       "orderPrefix": "MS-"}
      """;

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

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;

  private Tenant tenant;
  private String operatorToken;

  @BeforeEach
  void setUp() {
    tenant =
        tenantRepository.save(
            new Tenant("pl-%s".formatted(UUID.randomUUID()), "Platform Locations"));
    operatorToken =
        tokens.issueForOperator(UUID.randomUUID(), OperatorRole.ADMIN.tokenRoles()).value();
  }

  @Test
  void createUpdateArchiveAndRestore_runInTheTenantAndAuditTheOperator() throws Exception {
    String id =
        json.readTree(
                asOperator(post(locations()).content(NEW_LOCATION.formatted("main")))
                    .andExpect(status().isCreated())
                    .andExpect(matchesContract())
                    .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
                    .andReturn()
                    .getResponse()
                    .getContentAsString())
            .get("id")
            .asString();

    asOperator(
            put("%s/%s".formatted(locations(), id))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(DETAILS.formatted(TestData.email())))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.name").value("Uptown"));
    asOperator(get(locations()))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.content[0].id").value(id));
    asOperator(delete("%s/%s".formatted(locations(), id)).header(HttpHeaders.IF_MATCH, "\"1\""))
        .andExpect(status().isNoContent());
    asOperator(get("%s/%s".formatted(locations(), id))).andExpect(status().isNotFound());
    asOperator(get("%s/archived".formatted(locations())))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.content[0].id").value(id))
        .andExpect(jsonPath("$.content[0].slug").value("main"))
        .andExpect(jsonPath("$.page.totalElements").value(1));

    asOperator(post("%s/%s/restore".formatted(locations(), id)))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.name").value("Uptown"));
    asOperator(get("%s/%s".formatted(locations(), id))).andExpect(status().isOk());
    asOperator(post("%s/%s/restore".formatted(locations(), id))).andExpect(status().isNotFound());
    assertThat(tenantActions())
        .containsExactly(
            "OPERATOR:LOCATION_CREATED",
            "OPERATOR:LOCATION_UPDATED",
            "OPERATOR:LOCATION_ARCHIVED",
            "OPERATOR:LOCATION_RESTORED");
  }

  @Test
  void otherTenantsLocation_isNotFound() throws Exception {
    Tenant other = tenantRepository.save(new Tenant("pl-%s".formatted(UUID.randomUUID()), "Other"));
    String id =
        json.readTree(
                asOperator(post(locations()).content(NEW_LOCATION.formatted("main")))
                    .andReturn()
                    .getResponse()
                    .getContentAsString())
            .get("id")
            .asString();
    String otherLocations = "/api/v1/platform/tenants/%s/locations/%s".formatted(other.getId(), id);

    asOperator(get(otherLocations)).andExpect(status().isNotFound());
    asOperator(post("%s/restore".formatted(otherLocations))).andExpect(status().isNotFound());
  }

  @Test
  void unknownTenant_isNotFound() throws Exception {
    asOperator(get("/api/v1/platform/tenants/%s/locations".formatted(UUID.randomUUID())))
        .andExpect(status().isNotFound());
  }

  private String locations() {
    return "/api/v1/platform/tenants/%s/locations".formatted(tenant.getId());
  }

  private ResultActions asOperator(MockHttpServletRequestBuilder request) throws Exception {
    return mvc.perform(
        request
            .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(operatorToken))
            .contentType(MediaType.APPLICATION_JSON));
  }

  private List<String> tenantActions() {
    return JdbcClient.create(dataSource)
        .sql(
            """
            select actor_type || ':' || action from audit_events where tenant_id = ? \
            and target_type = 'location' order by created_at, id\
            """)
        .param(tenant.getId())
        .query(String.class)
        .list();
  }
}
