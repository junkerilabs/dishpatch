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

import dev.manish.dishpatch.loyalty.application.LoyaltyCampaigns;
import dev.manish.dishpatch.loyalty.application.LoyaltyLedger;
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
 * Campaign management through the whole filter chain against Postgres (KAN-131): the values each
 * type keeps, days of the week, item and location scopes that must exist, filters by status and
 * type, the points a campaign paid, optimistic locking, archive and restore, and tenant isolation.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class LoyaltyCampaignsIT {

  private static final String CAMPAIGNS = "/api/v1/loyalty/campaigns";

  private static final String CAMPAIGN =
      """
      {"name": "%s", "type": "%s", "multiplier": %s, "bonusPoints": %s, "menuItemIds": %s,
       "locationIds": %s, "daysOfWeek": %s, "startsAt": %s, "endsAt": %s, "active": %s}
      """;

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private LoyaltyLedger ledger;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;

  private JdbcClient jdbc;
  private TwoTenants tenants;
  private UUID ownerId;
  private UUID otherOwnerId;

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
    tenants =
        TwoTenants.create(
            tenantRepository, "lyc-%s".formatted(UUID.randomUUID().toString().substring(0, 8)));
    ownerId = user(tenants.owner());
    otherOwnerId = user(tenants.other());
  }

  @Test
  void create_itemBonus_onWeekendsAtOneLocation_withItsCreatorEtagAndAudit() throws Exception {
    UUID item = menuItem(tenants.owner());
    UUID location = TestLocations.insert(jdbc, tenants.owner().getId());
    String name = TestData.title();

    MvcResult result =
        as(
                "OWNER",
                tenants.owner(),
                post(CAMPAIGNS)
                    .content(
                        body(
                            name,
                            "ITEM_BONUS",
                            "\"2.00\"",
                            "25",
                            ids(item),
                            ids(location),
                            "[\"SUNDAY\", \"SATURDAY\"]",
                            null,
                            null,
                            true)))
            .andExpect(status().isCreated())
            .andExpect(matchesContract())
            .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
            .andExpect(jsonPath("$.name").value(name))
            .andExpect(jsonPath("$.bonusPoints").value(25))
            .andExpect(jsonPath("$.multiplier").doesNotExist())
            .andExpect(jsonPath("$.menuItemIds[0]").value(item.toString()))
            .andExpect(jsonPath("$.locationIds[0]").value(location.toString()))
            .andExpect(jsonPath("$.daysOfWeek[0]").value("SATURDAY"))
            .andExpect(jsonPath("$.daysOfWeek[1]").value("SUNDAY"))
            .andExpect(jsonPath("$.status").value("ACTIVE"))
            .andExpect(jsonPath("$.pointsAwarded").value(0))
            .andReturn();
    String id = idOf(result);

    assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION))
        .endsWith("%s/%s".formatted(CAMPAIGNS, id));
    assertThat(auditActions(id)).containsExactly("LOYALTY_CAMPAIGN_CREATED");
    assertThat(
            jdbc.sql("select created_by from loyalty_campaigns where id = :id")
                .param("id", UUID.fromString(id))
                .query(UUID.class)
                .single())
        .isEqualTo(ownerId);
  }

  @Test
  void create_birthday_dropsDaysAndLocations() throws Exception {
    UUID location = TestLocations.insert(jdbc, tenants.owner().getId());

    as(
            "OWNER",
            tenants.owner(),
            post(CAMPAIGNS)
                .content(
                    body(
                        TestData.title(),
                        "BIRTHDAY",
                        "\"3.00\"",
                        "100",
                        "[]",
                        ids(location),
                        "[\"MONDAY\"]",
                        null,
                        null,
                        true)))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.multiplier").doesNotExist())
        .andExpect(jsonPath("$.daysOfWeek").isEmpty())
        .andExpect(jsonPath("$.locationIds").isEmpty());
  }

  @Test
  void create_withoutTheValueOfItsTypeOrWithDatesOutOfOrder_isValidationFailed() throws Exception {
    String now = quoted(Instant.now());

    as(
            "OWNER",
            tenants.owner(),
            post(CAMPAIGNS)
                .content(
                    body(
                        TestData.title(),
                        "MULTIPLIER",
                        "\"1.00\"",
                        null,
                        "[]",
                        "[]",
                        "[]",
                        now,
                        now,
                        true)))
        .andExpect(status().isBadRequest())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.errors.length()").value(2));
    as(
            "OWNER",
            tenants.owner(),
            post(CAMPAIGNS)
                .content(
                    body(
                        TestData.title(),
                        "ITEM_BONUS",
                        null,
                        "5",
                        "[]",
                        "[]",
                        "[]",
                        null,
                        null,
                        true)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void create_namingThingsTheRestaurantDoesNotHave_isRefused() throws Exception {
    UUID theirItem = menuItem(tenants.other());
    UUID theirLocation = TestLocations.insert(jdbc, tenants.other().getId());

    as("OWNER", tenants.owner(), post(CAMPAIGNS).content(itemBonus(ids(theirItem), "[]")))
        .andExpect(status().isUnprocessableContent())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("LOYALTY_MENU_ITEM_UNKNOWN"));
    as(
            "OWNER",
            tenants.owner(),
            post(CAMPAIGNS).content(itemBonus(ids(menuItem(tenants.owner())), ids(theirLocation))))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("LOYALTY_LOCATION_UNKNOWN"));
  }

  @Test
  void create_orRestoreBeyondTheMostTheRulesRead_isRefusedUntilOneIsArchived() throws Exception {
    String spare = multiplier(true, null, null);
    as("OWNER", tenants.owner(), archive(spare, "\"0\"")).andExpect(status().isNoContent());
    jdbc.sql(
            """
            insert into loyalty_campaigns (id, tenant_id, name, type, multiplier, active)
            select gen_random_uuid(), :tenant, 'Campaign ' || n, 'MULTIPLIER', 2.00, false
              from generate_series(1, :count) n
            """)
        .param("tenant", tenants.owner().getId())
        .param("count", LoyaltyCampaigns.MAX_CAMPAIGNS)
        .update();

    as(
            "OWNER",
            tenants.owner(),
            post(CAMPAIGNS)
                .content(
                    body(
                        TestData.title(),
                        "MULTIPLIER",
                        "\"2.00\"",
                        null,
                        "[]",
                        "[]",
                        "[]",
                        null,
                        null,
                        true)))
        .andExpect(status().isUnprocessableContent())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("LOYALTY_CAMPAIGN_LIMIT"));
    as("OWNER", tenants.owner(), restore(spare))
        .andExpect(status().isUnprocessableContent())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("LOYALTY_CAMPAIGN_LIMIT"));
    jdbc.sql("update loyalty_campaigns set archived_at = now() where tenant_id = ? and name = ?")
        .params(tenants.owner().getId(), "Campaign 1")
        .update();
    as("OWNER", tenants.owner(), restore(spare)).andExpect(status().isOk());
  }

  @Test
  void list_filtersByStatusAndType_andShowsThePointsPaid() throws Exception {
    Instant now = Instant.now();
    final String running = multiplier(true, null, null);
    final String paused = multiplier(false, null, null);
    final String scheduled = multiplier(true, now.plusSeconds(86_400), null);
    final String ended = multiplier(true, now.minusSeconds(86_400), now.minusSeconds(60));
    String archived = multiplier(true, null, null);
    as("OWNER", tenants.owner(), archive(archived, "\"0\"")).andExpect(status().isNoContent());
    UUID member = member(tenants.owner());
    bonus(member, UUID.fromString(running), 40);
    bonus(member, UUID.fromString(running), 10);
    bonus(member(tenants.owner()), UUID.fromString(running), 5);

    assertIds(get(CAMPAIGNS), running, paused, scheduled, ended);
    assertIds(get(CAMPAIGNS).param("status", "PAUSED", "ENDED"), paused, ended);
    assertIds(get(CAMPAIGNS).param("status", "SCHEDULED"), scheduled);
    assertIds(get(CAMPAIGNS).param("status", "ARCHIVED"), archived);
    assertIds(get(CAMPAIGNS).param("type", "FIRST_ORDER"));
    as("MANAGER", tenants.owner(), get("%s/%s".formatted(CAMPAIGNS, running)))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.pointsAwarded").value(55))
        .andExpect(jsonPath("$.membersReached").value(2));
  }

  @Test
  void update_checksTheVersion_andRefusesAnArchivedCampaign() throws Exception {
    String campaign = multiplier(true, null, null);
    String name = TestData.title();
    String changed = body(name, "FIRST_ORDER", null, "75", "[]", "[]", "[]", null, null, true);

    as("OWNER", tenants.owner(), update(campaign, "\"0\"", changed))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.type").value("FIRST_ORDER"))
        .andExpect(jsonPath("$.bonusPoints").value(75));
    as("OWNER", tenants.owner(), update(campaign, "\"0\"", changed))
        .andExpect(status().isPreconditionFailed())
        .andExpect(matchesContract());
    as("OWNER", tenants.owner(), put("%s/%s".formatted(CAMPAIGNS, campaign)).content(changed))
        .andExpect(status().isPreconditionRequired());
    as("OWNER", tenants.owner(), archive(campaign, "\"1\"")).andExpect(status().isNoContent());
    as("OWNER", tenants.owner(), update(campaign, "\"2\"", changed))
        .andExpect(status().isConflict())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("LOYALTY_ARCHIVED"));
  }

  @Test
  void archiveAndRestore_keepThePointsPaid_andBringTheCampaignBackPaused() throws Exception {
    String campaign = multiplier(true, null, null);
    bonus(member(tenants.owner()), UUID.fromString(campaign), 30);

    as("OWNER", tenants.owner(), archive(campaign, "\"0\"")).andExpect(status().isNoContent());
    as("MANAGER", tenants.owner(), get("%s/%s".formatted(CAMPAIGNS, campaign)))
        .andExpect(jsonPath("$.status").value("ARCHIVED"))
        .andExpect(jsonPath("$.pointsAwarded").value(30));

    as(
            "OWNER",
            tenants.owner(),
            post("%s/%s/restore".formatted(CAMPAIGNS, campaign))
                .header(HttpHeaders.IF_MATCH, "\"1\""))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"2\""))
        .andExpect(jsonPath("$.status").value("PAUSED"))
        .andExpect(jsonPath("$.active").value(false));
    assertThat(auditActions(campaign))
        .containsExactly(
            "LOYALTY_CAMPAIGN_CREATED", "LOYALTY_CAMPAIGN_ARCHIVED", "LOYALTY_CAMPAIGN_RESTORED");
  }

  @Test
  void campaigns_areKeptApartByRestaurant_andOnlyOwnersChangeThem() throws Exception {
    String campaign = multiplier(true, null, null);

    as("OWNER", tenants.other(), get("%s/%s".formatted(CAMPAIGNS, campaign)))
        .andExpect(status().isNotFound())
        .andExpect(matchesContract());
    as("OWNER", tenants.other(), archive(campaign, "\"0\"")).andExpect(status().isNotFound());
    as("OWNER", tenants.other(), get(CAMPAIGNS)).andExpect(jsonPath("$.content").isEmpty());
    as("MANAGER", tenants.owner(), archive(campaign, "\"0\"")).andExpect(status().isForbidden());
    as("STAFF", tenants.owner(), get(CAMPAIGNS)).andExpect(status().isForbidden());
  }

  private static MockHttpServletRequestBuilder restore(String id) {
    return post("%s/%s/restore".formatted(CAMPAIGNS, id)).header(HttpHeaders.IF_MATCH, "\"1\"");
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

  private String multiplier(boolean active, Instant startsAt, Instant endsAt) throws Exception {
    String body =
        body(
            TestData.title(),
            "MULTIPLIER",
            "\"2.00\"",
            null,
            "[]",
            "[]",
            "[]",
            quoted(startsAt),
            quoted(endsAt),
            active);
    return idOf(
        as("OWNER", tenants.owner(), post(CAMPAIGNS).content(body))
            .andExpect(status().isCreated())
            .andReturn());
  }

  private static String itemBonus(String items, String locations) {
    return body(
        TestData.title(), "ITEM_BONUS", null, "10", items, locations, "[]", null, null, true);
  }

  private static String body(
      String name,
      String type,
      String multiplier,
      String bonus,
      String items,
      String locations,
      String days,
      String startsAt,
      String endsAt,
      boolean active) {
    return CAMPAIGN.formatted(
        name,
        type,
        orNull(multiplier),
        orNull(bonus),
        items,
        locations,
        days,
        orNull(startsAt),
        orNull(endsAt),
        active);
  }

  private static String orNull(String value) {
    return value == null ? "null" : value;
  }

  private static String quoted(Instant instant) {
    return instant == null ? null : "\"%s\"".formatted(instant.truncatedTo(ChronoUnit.SECONDS));
  }

  private static String ids(UUID id) {
    return "[\"%s\"]".formatted(id);
  }

  private MockHttpServletRequestBuilder update(String id, String ifMatch, String body) {
    return put("%s/%s".formatted(CAMPAIGNS, id))
        .header(HttpHeaders.IF_MATCH, ifMatch)
        .content(body);
  }

  private static MockHttpServletRequestBuilder archive(String id, String ifMatch) {
    return delete("%s/%s".formatted(CAMPAIGNS, id)).header(HttpHeaders.IF_MATCH, ifMatch);
  }

  private String idOf(MvcResult result) throws Exception {
    return json.readTree(result.getResponse().getContentAsString()).get("id").asString();
  }

  /** Signs in as a role; owners use their saved user, as campaigns record their creator. */
  private ResultActions as(String role, Tenant tenant, MockHttpServletRequestBuilder request)
      throws Exception {
    UUID subject =
        "OWNER".equals(role)
            ? (tenant.equals(tenants.owner()) ? ownerId : otherOwnerId)
            : UUID.randomUUID();
    String token =
        tokens
            .issueForTenant(TokenAudience.STAFF, subject, tenant.getId(), List.of(role), true)
            .value();
    return mvc.perform(
        request
            .header("X-Tenant", tenant.getSlug())
            .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token))
            .contentType(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  private List<String> auditActions(String campaignId) {
    return jdbc.sql(
            """
            select action from audit_events
             where target_type = 'loyalty_campaign' and target_id = :id
             order by created_at, id
            """)
        .param("id", campaignId)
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

  private UUID user(Tenant tenant) {
    UUID id = UUID.randomUUID();
    jdbc.sql(
            """
            insert into users (id, tenant_id, email, password_hash, name)
            values (:id, :tenantId, :email, 'not-a-real-hash', :name)
            """)
        .param("id", id)
        .param("tenantId", tenant.getId())
        .param("email", TestData.email())
        .param("name", TestData.fullName())
        .update();
    return id;
  }

  private UUID member(Tenant tenant) {
    UUID user = user(tenant);
    return TwoTenants.as(tenant, () -> ledger.memberFor(user).getId());
  }

  /** A campaign bonus written straight to the ledger: the list only sums the rows. */
  private void bonus(UUID member, UUID campaign, int points) {
    jdbc.sql(
            """
            insert into loyalty_ledger_entries
                (id, tenant_id, member_id, entry_type, points, balance_after, source_type,
                 source_id, campaign_id)
            values (:id, :tenantId, :member, 'CAMPAIGN_BONUS', :points, 0, 'ORDER', :source,
                    :campaign)
            """)
        .param("id", UUID.randomUUID())
        .param("tenantId", tenants.owner().getId())
        .param("member", member)
        .param("points", points)
        .param("source", UUID.randomUUID())
        .param("campaign", campaign)
        .update();
  }
}
