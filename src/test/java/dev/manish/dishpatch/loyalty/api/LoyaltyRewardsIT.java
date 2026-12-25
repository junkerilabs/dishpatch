package dev.manish.dishpatch.loyalty.api;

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

import dev.manish.dishpatch.loyalty.application.LoyaltyLedger;
import dev.manish.dishpatch.loyalty.application.LoyaltyRewards;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * The rewards catalog through the whole filter chain against Postgres (KAN-129): validation by
 * type, references that must exist, filters by status, type and a literal name search, redemptions
 * that were given back left out, optimistic locking, archive and restore, and tenant isolation.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class LoyaltyRewardsIT {

  private static final String REWARDS = "/api/v1/loyalty/rewards";

  private static final String FREE_ITEM =
      """
      {"name": "%s", "type": "FREE_ITEM", "pointsCost": 300, "menuItemId": "%s",
       "locationIds": %s, "active": true, "displayOrder": 1}
      """;

  private static final String AMOUNT_OFF =
      """
      {"name": "%s", "type": "AMOUNT_OFF", "pointsCost": 100, "amountOff": "5.00",
       "locationIds": [], "active": %s, "displayOrder": %d, "startsAt": %s, "endsAt": %s,
       "maxRedemptions": %s}
      """;

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private LoyaltyLedger ledger;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;

  private JdbcClient jdbc;
  private TwoTenants tenants;

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
    tenants =
        TwoTenants.create(
            tenantRepository, "lyr-%s".formatted(UUID.randomUUID().toString().substring(0, 8)));
  }

  @Test
  void create_freeItem_atOneLocation_withItsEtagAndAudit() throws Exception {
    UUID item = menuItem(tenants.owner());
    UUID location = TestLocations.insert(jdbc, tenants.owner().getId());
    String name = TestData.title();

    MvcResult result =
        as(
                "OWNER",
                tenants.owner(),
                post(REWARDS)
                    .content(FREE_ITEM.formatted(name, item, "[\"%s\"]".formatted(location))))
            .andExpect(status().isCreated())
            .andExpect(matchesContract())
            .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
            .andExpect(jsonPath("$.name").value(name))
            .andExpect(jsonPath("$.menuItemId").value(item.toString()))
            .andExpect(jsonPath("$.locationIds[0]").value(location.toString()))
            .andExpect(jsonPath("$.status").value("ACTIVE"))
            .andExpect(jsonPath("$.redemptionCount").value(0))
            .andReturn();
    String id = idOf(result);

    assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION))
        .endsWith("%s/%s".formatted(REWARDS, id));
    assertThat(auditActions(id)).containsExactly("LOYALTY_REWARD_CREATED");
  }

  @Test
  void create_keepsOnlyTheValueOfItsType() throws Exception {
    as(
            "OWNER",
            tenants.owner(),
            post(REWARDS)
                .content(
                    """
                    {"name": "%s", "type": "PERCENT_OFF", "pointsCost": 200, "percentOff": 15,
                     "maxDiscount": "8.00", "amountOff": "3.00", "menuItemId": "%s",
                     "locationIds": [], "active": true, "displayOrder": 0}
                    """
                        .formatted(TestData.title(), UUID.randomUUID())))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.percentOff").value(15))
        .andExpect(jsonPath("$.maxDiscount").value("8.00"))
        .andExpect(jsonPath("$.amountOff").doesNotExist())
        .andExpect(jsonPath("$.menuItemId").doesNotExist());
  }

  @Test
  void create_withoutTheValueOfItsTypeOrWithDatesOutOfOrder_isValidationFailed() throws Exception {
    String now = "\"%s\"".formatted(Instant.now().truncatedTo(ChronoUnit.SECONDS));
    as(
            "OWNER",
            tenants.owner(),
            post(REWARDS)
                .content(
                    """
                    {"name": "%s", "type": "FREE_ITEM", "pointsCost": 0, "locationIds": [],
                     "active": true, "displayOrder": 0, "startsAt": %s, "endsAt": %s}
                    """
                        .formatted(TestData.title(), now, now)))
        .andExpect(status().isBadRequest())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.errors.length()").value(3));
  }

  @Test
  void create_namingThingsTheRestaurantDoesNotHave_isRefused() throws Exception {
    UUID theirItem = menuItem(tenants.other());
    UUID theirLocation = TestLocations.insert(jdbc, tenants.other().getId());

    as(
            "OWNER",
            tenants.owner(),
            post(REWARDS).content(FREE_ITEM.formatted(TestData.title(), theirItem, "[]")))
        .andExpect(status().isUnprocessableContent())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("LOYALTY_MENU_ITEM_UNKNOWN"));
    as(
            "OWNER",
            tenants.owner(),
            post(REWARDS)
                .content(
                    FREE_ITEM.formatted(
                        TestData.title(),
                        menuItem(tenants.owner()),
                        "[\"%s\"]".formatted(theirLocation))))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("LOYALTY_LOCATION_UNKNOWN"));
    as(
            "OWNER",
            tenants.owner(),
            post(REWARDS)
                .content(
                    FREE_ITEM
                        .formatted(TestData.title(), menuItem(tenants.owner()), "[]")
                        .replace(
                            "\"active\"",
                            "\"minTierId\": \"%s\", \"active\"".formatted(UUID.randomUUID()))))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("LOYALTY_TIER_UNKNOWN"));
  }

  @Test
  void create_orRestoreBeyondTheMostTheRulesRead_isRefusedUntilOneIsArchived() throws Exception {
    String spare = amountOff(TestData.title(), true, 0, null, null, null);
    as(
            "OWNER",
            tenants.owner(),
            delete("%s/%s".formatted(REWARDS, spare)).header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isNoContent());
    jdbc.sql(
            """
            insert into loyalty_rewards (id, tenant_id, name, type, points_cost, amount_off, active)
            select gen_random_uuid(), :tenant, 'Reward ' || n, 'AMOUNT_OFF', 100, 5.00, false
              from generate_series(1, :count) n
            """)
        .param("tenant", tenants.owner().getId())
        .param("count", LoyaltyRewards.MAX_REWARDS)
        .update();

    as(
            "OWNER",
            tenants.owner(),
            post(REWARDS).content(amountOffBody(TestData.title(), true, 0, null, null, null)))
        .andExpect(status().isUnprocessableContent())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("LOYALTY_REWARD_LIMIT"));
    as("OWNER", tenants.owner(), restore(spare))
        .andExpect(status().isUnprocessableContent())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("LOYALTY_REWARD_LIMIT"));
    jdbc.sql("update loyalty_rewards set archived_at = now() where tenant_id = ? and name = ?")
        .params(tenants.owner().getId(), "Reward 1")
        .update();
    as("OWNER", tenants.owner(), restore(spare)).andExpect(status().isOk());
  }

  @Test
  void list_filtersByStatusAndType_andSearchesNamesLiterally() throws Exception {
    Instant now = Instant.now();
    String active = amountOff("50% off drinks", true, 1, null, null, null);
    String paused = amountOff("500 off", false, 2, null, null, null);
    String scheduled = amountOff("Soon_reward", true, 3, now.plusSeconds(86_400), null, null);
    final String expired =
        amountOff("Fun run", true, 4, now.minusSeconds(86_400), now.minusSeconds(60), null);
    String archived = amountOff("Gone reward", true, 5, null, null, null);
    as(
            "OWNER",
            tenants.owner(),
            delete("%s/%s".formatted(REWARDS, archived)).header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isNoContent());
    String free =
        idOf(
            as(
                    "OWNER",
                    tenants.owner(),
                    post(REWARDS)
                        .content(
                            FREE_ITEM.formatted(TestData.title(), menuItem(tenants.owner()), "[]")))
                .andExpect(status().isCreated())
                .andReturn());

    as("MANAGER", tenants.owner(), get(REWARDS))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.content.length()").value(5))
        // Equal display orders fall back to the id, so the older reward comes first.
        .andExpect(jsonPath("$.content[0].id").value(active))
        .andExpect(jsonPath("$.content[1].id").value(free));
    assertIds(get(REWARDS).param("status", "PAUSED", "SCHEDULED"), paused, scheduled);
    assertIds(get(REWARDS).param("status", "EXPIRED"), expired);
    assertIds(get(REWARDS).param("status", "ARCHIVED"), archived);
    assertIds(get(REWARDS).param("type", "FREE_ITEM"), free);
    assertIds(get(REWARDS).param("search", "50%"), active);
    assertIds(get(REWARDS).param("search", "N_R"), scheduled);
  }

  @Test
  void redemptions_leaveOutThoseGivenBack_andMakeTheRewardSoldOut() throws Exception {
    String reward = amountOff(TestData.title(), true, 1, null, null, 2);
    UUID member = member(tenants.owner());
    UUID first = redemption(member, UUID.fromString(reward), "REDEEM", -100, null);
    redemption(member, UUID.fromString(reward), "REDEEM_REVERSAL", 100, first);
    redemption(member, UUID.fromString(reward), "REDEEM", -100, null);

    as("MANAGER", tenants.owner(), get("%s/%s".formatted(REWARDS, reward)))
        .andExpect(jsonPath("$.redemptionCount").value(1))
        .andExpect(jsonPath("$.status").value("ACTIVE"));

    redemption(member, UUID.fromString(reward), "REDEEM", -100, null);

    as("MANAGER", tenants.owner(), get("%s/%s".formatted(REWARDS, reward)))
        .andExpect(jsonPath("$.redemptionCount").value(2))
        .andExpect(jsonPath("$.status").value("SOLD_OUT"));
    assertIds(get(REWARDS).param("status", "SOLD_OUT"), reward);
  }

  @Test
  void update_checksTheVersion_andRefusesAnArchivedReward() throws Exception {
    String reward = amountOff(TestData.title(), true, 1, null, null, null);
    String name = TestData.title();

    as(
            "OWNER",
            tenants.owner(),
            put("%s/%s".formatted(REWARDS, reward))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(amountOffBody(name, true, 7, null, null, null)))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.name").value(name))
        .andExpect(jsonPath("$.displayOrder").value(7));
    as(
            "OWNER",
            tenants.owner(),
            put("%s/%s".formatted(REWARDS, reward))
                .header(HttpHeaders.IF_MATCH, "\"0\"")
                .content(amountOffBody(name, true, 8, null, null, null)))
        .andExpect(status().isPreconditionFailed())
        .andExpect(matchesContract());
    as(
            "OWNER",
            tenants.owner(),
            put("%s/%s".formatted(REWARDS, reward))
                .content(amountOffBody(name, true, 8, null, null, null)))
        .andExpect(status().isPreconditionRequired());
    as(
            "OWNER",
            tenants.owner(),
            delete("%s/%s".formatted(REWARDS, reward)).header(HttpHeaders.IF_MATCH, "\"1\""))
        .andExpect(status().isNoContent());
    as(
            "OWNER",
            tenants.owner(),
            put("%s/%s".formatted(REWARDS, reward))
                .header(HttpHeaders.IF_MATCH, "\"2\"")
                .content(amountOffBody(name, true, 8, null, null, null)))
        .andExpect(status().isConflict())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("LOYALTY_ARCHIVED"));
  }

  @Test
  void archiveAndRestore_keepPastRedemptions_andBringTheRewardBackPaused() throws Exception {
    String reward = amountOff(TestData.title(), true, 1, null, null, null);
    redemption(member(tenants.owner()), UUID.fromString(reward), "REDEEM", -100, null);

    as(
            "OWNER",
            tenants.owner(),
            delete("%s/%s".formatted(REWARDS, reward)).header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isNoContent());
    as("MANAGER", tenants.owner(), get("%s/%s".formatted(REWARDS, reward)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("ARCHIVED"))
        .andExpect(jsonPath("$.redemptionCount").value(1))
        .andExpect(jsonPath("$.archivedAt").exists());

    as(
            "OWNER",
            tenants.owner(),
            post("%s/%s/restore".formatted(REWARDS, reward)).header(HttpHeaders.IF_MATCH, "\"1\""))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"2\""))
        .andExpect(jsonPath("$.status").value("PAUSED"))
        .andExpect(jsonPath("$.active").value(false))
        .andExpect(jsonPath("$.archivedAt").doesNotExist());
    assertThat(auditActions(reward))
        .containsExactly(
            "LOYALTY_REWARD_CREATED", "LOYALTY_REWARD_ARCHIVED", "LOYALTY_REWARD_RESTORED");
  }

  @Test
  void rewards_areKeptApartByRestaurant_andOnlyOwnersChangeThem() throws Exception {
    String reward = amountOff(TestData.title(), true, 1, null, null, null);

    as("OWNER", tenants.other(), get("%s/%s".formatted(REWARDS, reward)))
        .andExpect(status().isNotFound())
        .andExpect(matchesContract());
    as(
            "OWNER",
            tenants.other(),
            post("%s/%s/restore".formatted(REWARDS, reward)).header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isNotFound());
    as("OWNER", tenants.other(), get(REWARDS)).andExpect(jsonPath("$.content").isEmpty());
    as(
            "MANAGER",
            tenants.owner(),
            delete("%s/%s".formatted(REWARDS, reward)).header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isForbidden());
    as("STAFF", tenants.owner(), get(REWARDS)).andExpect(status().isForbidden());
  }

  private static MockHttpServletRequestBuilder restore(String id) {
    return post("%s/%s/restore".formatted(REWARDS, id)).header(HttpHeaders.IF_MATCH, "\"1\"");
  }

  private void assertIds(MockHttpServletRequestBuilder request, String... ids) throws Exception {
    MvcResult result =
        as("MANAGER", tenants.owner(), request).andExpect(status().isOk()).andReturn();
    List<String> found =
        json.readTree(result.getResponse().getContentAsString())
            .get("content")
            .valueStream()
            .map(node -> node.get("id").asString())
            .toList();
    assertThat(found).containsExactlyInAnyOrder(ids);
  }

  private String amountOff(
      String name, boolean active, int order, Instant startsAt, Instant endsAt, Integer max)
      throws Exception {
    return idOf(
        as(
                "OWNER",
                tenants.owner(),
                post(REWARDS).content(amountOffBody(name, active, order, startsAt, endsAt, max)))
            .andExpect(status().isCreated())
            .andReturn());
  }

  private static String amountOffBody(
      String name, boolean active, int order, Instant startsAt, Instant endsAt, Integer max) {
    return AMOUNT_OFF.formatted(
        name,
        active,
        order,
        quoted(startsAt),
        quoted(endsAt),
        max == null ? "null" : max.toString());
  }

  private static String quoted(Instant instant) {
    return instant == null ? "null" : "\"%s\"".formatted(instant.truncatedTo(ChronoUnit.SECONDS));
  }

  private String idOf(MvcResult result) throws Exception {
    return json.readTree(result.getResponse().getContentAsString()).get("id").asString();
  }

  private ResultActions as(String role, Tenant tenant, MockHttpServletRequestBuilder request)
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

  private List<String> auditActions(String rewardId) {
    return jdbc.sql(
            """
            select action from audit_events
             where target_type = 'loyalty_reward' and target_id = :id
             order by created_at, id
            """)
        .param("id", rewardId)
        .query(String.class)
        .list();
  }

  /** A shared menu item in a new category, written straight to the tables. */
  private UUID menuItem(Tenant tenant) {
    UUID category = UUID.randomUUID();
    UUID item = UUID.randomUUID();
    jdbc.sql(
            """
            insert into menu_categories (id, tenant_id, name, sort_order)
            select :id, :tenantId, :name, count(*) from menu_categories where tenant_id = :tenantId
            """)
        .param("id", category)
        .param("tenantId", tenant.getId())
        .param("name", TestData.title())
        .update();
    jdbc.sql(
            """
            insert into menu_items (id, tenant_id, category_id, name, price, sort_order)
            values (:id, :tenantId, :category, :name, 9.50, 0)
            """)
        .param("id", item)
        .param("tenantId", tenant.getId())
        .param("category", category)
        .param("name", TestData.title())
        .update();
    return item;
  }

  private UUID member(Tenant tenant) {
    UUID user = UUID.randomUUID();
    jdbc.sql(
            """
            insert into users (id, tenant_id, email, password_hash, name)
            values (:id, :tenantId, :email, 'not-a-real-hash', :name)
            """)
        .param("id", user)
        .param("tenantId", tenant.getId())
        .param("email", TestData.email())
        .param("name", TestData.fullName())
        .update();
    return TwoTenants.as(tenant, () -> ledger.memberFor(user).getId());
  }

  /** A redemption row written straight to the ledger: the catalog only counts the rows. */
  private UUID redemption(UUID member, UUID reward, String type, int points, UUID reverses) {
    UUID id = UUID.randomUUID();
    jdbc.sql(
            """
            insert into loyalty_ledger_entries
                (id, tenant_id, member_id, entry_type, points, balance_after, source_type,
                 source_id, reward_id, reverses_entry_id)
            values (:id, :tenantId, :member, :type, :points, 0, 'ORDER', :source, :reward,
                    :reverses)
            """)
        .param("id", id)
        .param("tenantId", tenants.owner().getId())
        .param("member", member)
        .param("type", type)
        .param("points", points)
        .param("source", UUID.randomUUID())
        .param("reward", reward)
        .param("reverses", reverses, java.sql.Types.OTHER)
        .update();
    return id;
  }
}
