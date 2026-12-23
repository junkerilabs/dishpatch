package dev.manish.dishpatch.loyalty.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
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
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TwoTenants;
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
 * The public loyalty program through the whole filter chain against Postgres (KAN-122): open to
 * anyone, empty while off, listing tiers, rewards on offer and campaigns running now, cached per
 * restaurant and evicted by every change to the settings, tiers, rewards and campaigns.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class LoyaltyProgramIT {

  private static final String LOYALTY = "/api/v1/loyalty";
  private static final String PROGRAM = LOYALTY + "/program";

  private static final String SETTINGS =
      """
      {"enabled": %s, "pointsPerDollar": "2.00", "pointsDiscountEnabled": true,
       "redeemPoints": 100, "redeemValue": "5.00", "minRedeemPoints": 100,
       "maxRedeemPercent": 50, "signupBonus": 25, "tiersEnabled": true,
       "tierWindowMonths": 12, "expiryEnabled": false, "expiryMonths": 12, "locationIds": []}
      """;

  private static final String REWARD =
      """
      {"name": "%s", "type": "AMOUNT_OFF", "pointsCost": 100, "amountOff": "5.00",
       "locationIds": %s, "active": %s, "displayOrder": %d, "minTierId": %s}
      """;

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;

  private JdbcClient jdbc;
  private TwoTenants tenants;

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
    tenants =
        TwoTenants.create(
            tenantRepository, "lyp-%s".formatted(UUID.randomUUID().toString().substring(0, 8)));
  }

  @Test
  void program_isOpenToAnyone_andEmptyWhileOff() throws Exception {
    anonymous(tenants.owner())
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("max-age=60")))
        .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("public")))
        .andExpect(header().stringValues(HttpHeaders.VARY, hasItem("X-Tenant")))
        .andExpect(jsonPath("$.enabled").value(false))
        .andExpect(jsonPath("$.redeemValue").value("5.00"))
        .andExpect(jsonPath("$.tiers").isEmpty())
        .andExpect(jsonPath("$.rewards").isEmpty())
        .andExpect(jsonPath("$.campaigns").isEmpty());
  }

  @Test
  void program_listsTiersRewardsOnOfferAndCampaignsRunningNow() throws Exception {
    Tenant tenant = tenants.owner();
    UUID location = TestLocations.insert(jdbc, tenant.getId());
    owner(
            tenant,
            put(LOYALTY + "/settings")
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(SETTINGS.formatted(true)))
        .andExpect(status().isOk());
    String gold =
        id(
            owner(
                tenant,
                post(LOYALTY + "/tiers")
                    .content(
                        """
                        {"name": "Gold", "minPoints": 500, "earnMultiplier": "1.50",
                         "benefits": "Free delivery", "active": true}
                        """)));
    String goldOnly = reward(tenant, "[]", true, 1, "\"%s\"".formatted(gold));
    String nearby = reward(tenant, "[\"%s\"]".formatted(location), true, 2, "null");
    reward(tenant, "[]", false, 0, "null");
    String campaign =
        id(
            owner(
                tenant,
                post(LOYALTY + "/campaigns")
                    .content(
                        """
                        {"name": "%s", "type": "MULTIPLIER", "multiplier": "2.00",
                         "menuItemIds": [], "locationIds": [], "daysOfWeek": ["MONDAY"],
                         "active": true}
                        """
                            .formatted(TestData.title()))));

    anonymous(tenant)
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.enabled").value(true))
        .andExpect(jsonPath("$.pointsPerDollar").value("2.00"))
        .andExpect(jsonPath("$.signupBonus").value(25))
        .andExpect(jsonPath("$.tiers[0].id").value(gold))
        .andExpect(jsonPath("$.tiers[0].benefits").value("Free delivery"))
        .andExpect(jsonPath("$.rewards", hasSize(2)))
        .andExpect(jsonPath("$.rewards[0].id").value(goldOnly))
        .andExpect(jsonPath("$.rewards[0].minTierName").value("Gold"))
        .andExpect(jsonPath("$.rewards[1].id").value(nearby))
        .andExpect(jsonPath("$.rewards[1].locationIds[0]").value(location.toString()))
        .andExpect(jsonPath("$.campaigns[0].id").value(campaign))
        .andExpect(jsonPath("$.campaigns[0].daysOfWeek[0]").value("MONDAY"));
  }

  @Test
  void everyChange_evictsTheCachedProgram() throws Exception {
    Tenant tenant = tenants.owner();
    owner(
            tenant,
            put(LOYALTY + "/settings")
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(SETTINGS.formatted(true)))
        .andExpect(status().isOk());
    String first = reward(tenant, "[]", true, 1, "null");
    anonymous(tenant).andExpect(jsonPath("$.rewards", hasSize(1)));

    String second = reward(tenant, "[]", true, 2, "null");
    anonymous(tenant)
        .andExpect(jsonPath("$.rewards", hasSize(2)))
        .andExpect(jsonPath("$.rewards[1].id").value(second));

    owner(tenant, delete(LOYALTY + "/rewards/" + first).header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isNoContent());
    anonymous(tenant)
        .andExpect(jsonPath("$.rewards", hasSize(1)))
        .andExpect(jsonPath("$.rewards[0].id").value(second));

    owner(
            tenant,
            post(LOYALTY + "/tiers")
                .content(
                    "{\"name\": \"Silver\", \"minPoints\": 0, \"earnMultiplier\": \"1.00\","
                        + " \"active\": true}"))
        .andExpect(status().isCreated());
    anonymous(tenant).andExpect(jsonPath("$.tiers[0].name").value("Silver"));

    owner(
            tenant,
            put(LOYALTY + "/settings")
                .header(HttpHeaders.IF_MATCH, "\"1\"")
                .content(SETTINGS.formatted(false)))
        .andExpect(status().isOk());
    anonymous(tenant)
        .andExpect(jsonPath("$.enabled").value(false))
        .andExpect(jsonPath("$.rewards").isEmpty());
  }

  @Test
  void program_isKeptApartByRestaurant() throws Exception {
    owner(
            tenants.owner(),
            put(LOYALTY + "/settings")
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(SETTINGS.formatted(true)))
        .andExpect(status().isOk());
    reward(tenants.owner(), "[]", true, 0, "null");
    anonymous(tenants.owner()).andExpect(jsonPath("$.rewards", hasSize(1)));

    anonymous(tenants.other())
        .andExpect(jsonPath("$.enabled").value(false))
        .andExpect(jsonPath("$.rewards").isEmpty());
  }

  private String reward(Tenant tenant, String locations, boolean active, int order, String tier)
      throws Exception {
    return id(
        owner(
            tenant,
            post(LOYALTY + "/rewards")
                .content(REWARD.formatted(TestData.title(), locations, active, order, tier))));
  }

  private String id(ResultActions created) throws Exception {
    String body =
        created.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    return json.readTree(body).get("id").asString();
  }

  private ResultActions anonymous(Tenant tenant) throws Exception {
    return mvc.perform(get(PROGRAM).header("X-Tenant", tenant.getSlug()));
  }

  private ResultActions owner(Tenant tenant, MockHttpServletRequestBuilder request)
      throws Exception {
    // Campaigns record who made them, so the owner is a real user.
    UUID owner = UUID.randomUUID();
    jdbc.sql(
            """
            insert into users (id, tenant_id, email, password_hash, name)
            values (:id, :tenantId, :email, 'not-a-real-hash', :name)
            """)
        .param("id", owner)
        .param("tenantId", tenant.getId())
        .param("email", TestData.email())
        .param("name", TestData.fullName())
        .update();
    String token =
        tokens
            .issueForTenant(TokenAudience.STAFF, owner, tenant.getId(), List.of("OWNER"), true)
            .value();
    return mvc.perform(
        request
            .header("X-Tenant", tenant.getSlug())
            .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token))
            .contentType(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }
}
