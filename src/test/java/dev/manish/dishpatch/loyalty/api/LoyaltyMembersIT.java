package dev.manish.dishpatch.loyalty.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.loyalty.application.LoyaltyLedger;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry.Source;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry.Type;
import dev.manish.dishpatch.loyalty.domain.LedgerPosting;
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
 * A customer's own loyalty account through the whole filter chain against Postgres (KAN-125): their
 * standing with tier progress, joining and leaving with the balance kept, history paged by cursor
 * without staff notes, the catalog with what is unlocked, customers only, and each customer seeing
 * only their own restaurant's account.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class LoyaltyMembersIT {

  private static final String LOYALTY = "/api/v1/loyalty";
  private static final String ME = LOYALTY + "/me";

  private static final String SETTINGS =
      """
      {"enabled": true, "pointsPerDollar": "1.00", "pointsDiscountEnabled": true,
       "redeemPoints": 100, "redeemValue": "5.00", "minRedeemPoints": 100,
       "maxRedeemPercent": 50, "signupBonus": 0, "tiersEnabled": true,
       "tierWindowMonths": 12, "expiryEnabled": true, "expiryMonths": 6, "locationIds": []}
      """;

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private LoyaltyLedger ledger;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;

  private JdbcClient jdbc;
  private TwoTenants tenants;
  private Tenant tenant;
  private UUID customer;

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
    tenants =
        TwoTenants.create(
            tenantRepository, "lym-%s".formatted(UUID.randomUUID().toString().substring(0, 8)));
    tenant = tenants.owner();
    customer = user(tenant);
  }

  @Test
  void me_beforeEarning_isAllZeros() throws Exception {
    as(customer, get(ME))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.programEnabled").value(false))
        .andExpect(jsonPath("$.status").value("NOT_JOINED"))
        .andExpect(jsonPath("$.balance").value(0))
        .andExpect(jsonPath("$.joinedAt").doesNotExist())
        .andExpect(jsonPath("$.tier").doesNotExist());
  }

  @Test
  void me_showsBalanceValueExpiryTierAndProgress() throws Exception {
    enableProgram();
    String gold = tier("Gold", 500);
    String platinum = tier("Platinum", 1000);
    earn(customer, 600);

    as(customer, get(ME))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.programEnabled").value(true))
        .andExpect(jsonPath("$.status").value("JOINED"))
        .andExpect(jsonPath("$.balance").value(600))
        .andExpect(jsonPath("$.balanceValue").value("30.00"))
        .andExpect(jsonPath("$.lifetimePoints").value(600))
        .andExpect(jsonPath("$.lastActivityAt").exists())
        .andExpect(jsonPath("$.expiresAt").exists())
        .andExpect(jsonPath("$.tier.id").value(gold))
        .andExpect(jsonPath("$.tier.earnMultiplier").value("1.50"))
        .andExpect(jsonPath("$.qualifyingPoints").value(600))
        .andExpect(jsonPath("$.nextTier.id").value(platinum))
        .andExpect(jsonPath("$.nextTier.pointsNeeded").value(400));
  }

  @Test
  void balanceValue_countsOnlyWholeBlocks_asCheckoutDoes() throws Exception {
    enableProgram();

    earn(customer, 99);
    expectBalance(99, "0.00");
    earn(customer, 1);
    expectBalance(100, "5.00");
    earn(customer, 62);
    expectBalance(162, "5.00");
    earn(customer, 38);
    expectBalance(200, "10.00");
  }

  private void expectBalance(int points, String value) throws Exception {
    as(customer, get(ME))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.balance").value(points))
        .andExpect(jsonPath("$.balanceValue").value(value));
  }

  @Test
  void leaveAndJoin_keepTheBalance_andAreAuditedOnce() throws Exception {
    earn(customer, 300);

    as(customer, post(ME + "/leave"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.status").value("LEFT"))
        .andExpect(jsonPath("$.leftAt").exists())
        .andExpect(jsonPath("$.balance").value(300));
    as(customer, post(ME + "/leave")).andExpect(jsonPath("$.status").value("LEFT"));
    as(customer, post(ME + "/join"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("JOINED"))
        .andExpect(jsonPath("$.leftAt").doesNotExist())
        .andExpect(jsonPath("$.balance").value(300));

    assertThat(auditActions()).containsExactly("LOYALTY_MEMBER_LEFT", "LOYALTY_MEMBER_JOINED");
  }

  @Test
  void firstJoin_isAudited() throws Exception {
    as(customer, post(ME + "/join")).andExpect(jsonPath("$.status").value("JOINED"));
    as(customer, post(ME + "/join")).andExpect(jsonPath("$.status").value("JOINED"));

    assertThat(auditActions()).containsExactly("LOYALTY_MEMBER_JOINED");
  }

  @Test
  void birthday_keepsMonthAndDay_refusesDaysNotInTheMonth_andIsAuditedWhenItChanges()
      throws Exception {
    as(customer, put(ME + "/birthday").content("{\"month\": 2, \"day\": 29}"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.status").value("JOINED"))
        .andExpect(jsonPath("$.birthMonth").value(2))
        .andExpect(jsonPath("$.birthDay").value(29));
    as(customer, put(ME + "/birthday").content("{\"month\": 2, \"day\": 29}"))
        .andExpect(status().isOk());
    as(customer, get(ME)).andExpect(jsonPath("$.birthMonth").value(2));

    for (String refused :
        List.of(
            "{\"month\": 4, \"day\": 31}",
            "{\"month\": 13, \"day\": 1}",
            "{\"month\": 6, \"day\": 0}",
            "{\"month\": 6}")) {
      as(customer, put(ME + "/birthday").content(refused))
          .andExpect(status().isBadRequest())
          .andExpect(matchesContract());
    }
    as(customer, put(ME + "/birthday").content("{\"month\": 7, \"day\": 14}"))
        .andExpect(jsonPath("$.birthMonth").value(7))
        .andExpect(jsonPath("$.birthDay").value(14));

    assertThat(auditActions())
        .containsExactly(
            "LOYALTY_MEMBER_JOINED", "LOYALTY_MEMBER_BIRTHDAY_SET", "LOYALTY_MEMBER_BIRTHDAY_SET");
  }

  @Test
  void customerWhoNeverEarned_canLeaveAndJoin_butAnUnknownAccountCannot() throws Exception {
    as(customer, post(ME + "/leave")).andExpect(jsonPath("$.status").value("LEFT"));
    as(customer, post(ME + "/join")).andExpect(jsonPath("$.status").value("JOINED"));

    as(UUID.randomUUID(), post(ME + "/join"))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("LOYALTY_MEMBER_NOT_FOUND"));
  }

  @Test
  void transactions_pageByCursorNewestFirst_filterByType_andHideStaffNotes() throws Exception {
    enableProgram();
    String reward = reward("[]", 100, null);
    earn(customer, 500);
    UUID member = TwoTenants.as(tenant, () -> ledger.memberFor(customer).getId());
    TwoTenants.as(
        tenant,
        () ->
            ledger.post(
                LedgerPosting.of(member, Type.REDEEM, -100, Source.ORDER, UUID.randomUUID())
                    .withReward(UUID.fromString(reward))));
    TwoTenants.as(
        tenant,
        () ->
            ledger.post(
                LedgerPosting.of(member, Type.ADJUSTMENT, 25, Source.ADJUSTMENT, UUID.randomUUID())
                    .withReason("Sorry for the wait", "Comped after a complaint")));

    String body =
        as(customer, get(ME + "/transactions").param("size", "2"))
            .andExpect(status().isOk())
            .andExpect(matchesContract())
            .andExpect(jsonPath("$.transactions", hasSize(2)))
            .andExpect(jsonPath("$.transactions[0].type").value("ADJUSTMENT"))
            .andExpect(jsonPath("$.transactions[0].reason").value("Sorry for the wait"))
            .andExpect(jsonPath("$.transactions[0].internalNote").doesNotExist())
            .andExpect(jsonPath("$.transactions[0].createdBy").doesNotExist())
            .andExpect(jsonPath("$.transactions[1].type").value("REDEEM"))
            .andExpect(jsonPath("$.transactions[1].rewardId").value(reward))
            .andExpect(jsonPath("$.transactions[1].rewardName").exists())
            .andExpect(jsonPath("$.nextCursor").exists())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String cursor = json.readTree(body).get("nextCursor").asString();

    as(customer, get(ME + "/transactions").param("size", "2").param("cursor", cursor))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.transactions", hasSize(1)))
        .andExpect(jsonPath("$.transactions[0].type").value("EARN"))
        .andExpect(jsonPath("$.transactions[0].balanceAfter").value(500))
        .andExpect(jsonPath("$.nextCursor").doesNotExist());
    as(customer, get(ME + "/transactions").param("type", "EARN", "REDEEM"))
        .andExpect(jsonPath("$.transactions", hasSize(2)));
    as(customer, get(ME + "/transactions").param("cursor", "not-a-cursor"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("LOYALTY_CURSOR_INVALID"));
    as(customer, get(ME + "/transactions").param("size", "101")).andExpect(status().isBadRequest());
  }

  @Test
  void rewards_showWhatIsUnlocked_andListLocationLimitedOnesWhenNoLocationIsGiven()
      throws Exception {
    enableProgram();
    UUID here = TestLocations.insert(jdbc, tenant.getId());
    final UUID there = TestLocations.insert(jdbc, tenant.getId());
    String platinum = tier("Platinum", 1000);
    String cheap = reward("[]", 100, null);
    String dear = reward("[]", 400, null);
    String local = reward("[\"%s\"]".formatted(here), 100, null);
    String exclusive = reward("[]", 100, platinum);
    earn(customer, 300);

    as(customer, get(ME + "/rewards"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.programEnabled").value(true))
        .andExpect(jsonPath("$.balance").value(300))
        .andExpect(jsonPath("$.rewards", hasSize(4)))
        .andExpect(jsonPath("$.rewards[?(@.id == '%s')].unlocked".formatted(cheap)).value(true))
        .andExpect(
            jsonPath("$.rewards[?(@.id == '%s')].reason".formatted(dear))
                .value("NOT_ENOUGH_POINTS"))
        .andExpect(jsonPath("$.rewards[?(@.id == '%s')].pointsNeeded".formatted(dear)).value(100))
        .andExpect(
            jsonPath("$.rewards[?(@.id == '%s')].limitedToSomeLocations".formatted(local))
                .value(true))
        .andExpect(
            jsonPath("$.rewards[?(@.id == '%s')].reason".formatted(exclusive))
                .value("TIER_REQUIRED"))
        .andExpect(
            jsonPath("$.rewards[?(@.id == '%s')].minTierName".formatted(exclusive))
                .value("Platinum"));
    as(customer, get(ME + "/rewards").param("locationId", here.toString()))
        .andExpect(jsonPath("$.rewards", hasSize(4)))
        .andExpect(
            jsonPath("$.rewards[?(@.id == '%s')].limitedToSomeLocations".formatted(local))
                .value(false));
    as(customer, get(ME + "/rewards").param("locationId", there.toString()))
        .andExpect(jsonPath("$.rewards", hasSize(3)))
        .andExpect(jsonPath("$.rewards[?(@.id == '%s')]".formatted(local)).isEmpty());

    as(customer, post(ME + "/leave")).andExpect(status().isOk());
    as(customer, get(ME + "/rewards"))
        .andExpect(jsonPath("$.status").value("LEFT"))
        .andExpect(jsonPath("$.rewards").isEmpty());
  }

  @Test
  void accounts_areForCustomersOnly_andKeptApartByRestaurant() throws Exception {
    earn(customer, 300);

    mvc.perform(get(ME).header("X-Tenant", tenant.getSlug())).andExpect(status().isUnauthorized());
    staff(get(ME)).andExpect(status().isForbidden());
    staff(post(ME + "/join")).andExpect(status().isForbidden());

    // The same user id in another restaurant has no account there.
    String token =
        tokens
            .issueForTenant(
                TokenAudience.CUSTOMER,
                customer,
                tenants.other().getId(),
                List.of("CUSTOMER"),
                true)
            .value();
    mvc.perform(
            get(ME + "/transactions")
                .header("X-Tenant", tenants.other().getSlug())
                .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.transactions").isEmpty());
  }

  private void enableProgram() throws Exception {
    owner(put(LOYALTY + "/settings").header(HttpHeaders.IF_MATCH, "\"0\"").content(SETTINGS))
        .andExpect(status().isOk());
  }

  private String tier(String name, int minPoints) throws Exception {
    return id(
        owner(
            post(LOYALTY + "/tiers")
                .content(
                    """
                    {"name": "%s", "minPoints": %d, "earnMultiplier": "1.50", "active": true}
                    """
                        .formatted(name, minPoints))));
  }

  private String reward(String locations, int cost, String tierId) throws Exception {
    return id(
        owner(
            post(LOYALTY + "/rewards")
                .content(
                    """
                    {"name": "%s", "type": "AMOUNT_OFF", "pointsCost": %d, "amountOff": "5.00",
                     "locationIds": %s, "active": true, "displayOrder": 0, "minTierId": %s}
                    """
                        .formatted(
                            TestData.title(),
                            cost,
                            locations,
                            tierId == null ? "null" : "\"%s\"".formatted(tierId)))));
  }

  private void earn(UUID user, int points) {
    TwoTenants.as(
        tenant,
        () ->
            ledger.post(
                LedgerPosting.of(
                    ledger.memberFor(user).getId(),
                    Type.EARN,
                    points,
                    Source.ORDER,
                    UUID.randomUUID())));
  }

  private String id(ResultActions created) throws Exception {
    String body =
        created.andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
    return json.readTree(body).get("id").asString();
  }

  private List<String> auditActions() {
    return jdbc.sql(
            """
            select action from audit_events
             where tenant_id = :tenantId and target_type = 'loyalty_member'
             order by created_at, id
            """)
        .param("tenantId", tenant.getId())
        .query(String.class)
        .list();
  }

  private ResultActions as(UUID user, MockHttpServletRequestBuilder request) throws Exception {
    String token =
        tokens
            .issueForTenant(TokenAudience.CUSTOMER, user, tenant.getId(), List.of("CUSTOMER"), true)
            .value();
    return mvc.perform(
        request
            .header("X-Tenant", tenant.getSlug())
            .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token))
            .contentType(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  private ResultActions owner(MockHttpServletRequestBuilder request) throws Exception {
    return staffAs("OWNER", request);
  }

  private ResultActions staff(MockHttpServletRequestBuilder request) throws Exception {
    return staffAs("STAFF", request);
  }

  private ResultActions staffAs(String role, MockHttpServletRequestBuilder request)
      throws Exception {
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

  private UUID user(Tenant owner) {
    UUID user = UUID.randomUUID();
    jdbc.sql(
            """
            insert into users (id, tenant_id, email, password_hash, name)
            values (:id, :tenantId, :email, 'not-a-real-hash', :name)
            """)
        .param("id", user)
        .param("tenantId", owner.getId())
        .param("email", TestData.email())
        .param("name", TestData.fullName())
        .update();
    return user;
  }
}
