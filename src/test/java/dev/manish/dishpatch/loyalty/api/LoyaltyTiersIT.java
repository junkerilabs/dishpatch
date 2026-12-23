package dev.manish.dishpatch.loyalty.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.loyalty.application.LoyaltyLedger;
import dev.manish.dishpatch.loyalty.application.TierRefresh;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry.Source;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry.Type;
import dev.manish.dishpatch.loyalty.domain.LedgerPosting;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.security.AccessTokenIssuer;
import dev.manish.dishpatch.shared.security.TokenAudience;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.time.Duration;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * Tier management through the whole filter chain against Postgres (KAN-130): unique names and
 * thresholds, optimistic locking, archive, tenant isolation, and the background refresh that moves
 * members to the tier their points reach, in batches, with one audit row per change.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class LoyaltyTiersIT {

  private static final String TIERS = "/api/v1/loyalty/tiers";

  private static final String TIER =
      """
      {"name": "%s", "minPoints": %d, "earnMultiplier": "%s", "benefits": "Free drink",
       "active": true}
      """;

  private static final String TIERS_ON =
      """
      {"enabled": true, "pointsPerDollar": "1.00", "pointsDiscountEnabled": true,
       "redeemPoints": 100, "redeemValue": "5.00", "minRedeemPoints": 100,
       "maxRedeemPercent": 50, "signupBonus": 0, "tiersEnabled": true,
       "tierWindowMonths": 0, "expiryEnabled": false, "expiryMonths": 12, "locationIds": []}
      """;

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private LoyaltyLedger ledger;
  @Autowired private TierRefresh refresh;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;

  private JdbcClient jdbc;
  private TwoTenants tenants;

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
    tenants =
        TwoTenants.create(
            tenantRepository, "lyt-%s".formatted(UUID.randomUUID().toString().substring(0, 8)));
  }

  @Test
  void create_byOwner_addsTheTierWithItsEtagAndAuditsIt() throws Exception {
    String name = TestData.title();

    MvcResult result =
        as("OWNER", tenants.owner(), post(TIERS).content(TIER.formatted(name, 100, "1.50")))
            .andExpect(status().isCreated())
            .andExpect(matchesContract())
            .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
            .andExpect(jsonPath("$.name").value(name))
            .andExpect(jsonPath("$.earnMultiplier").value("1.50"))
            .andExpect(jsonPath("$.active").value(true))
            .andExpect(jsonPath("$.memberCount").value(0))
            .andExpect(jsonPath("$.archivedAt").doesNotExist())
            .andReturn();
    String id = idOf(result);

    assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION))
        .endsWith("%s/%s".formatted(TIERS, id));
    assertThat(auditActions(id)).containsExactly("LOYALTY_TIER_CREATED");
  }

  @Test
  void create_sameNameInAnyCaseOrSameThreshold_isConflict() throws Exception {
    String name = TestData.title();
    create(tenants.owner(), name, 100);

    as(
            "OWNER",
            tenants.owner(),
            post(TIERS).content(TIER.formatted(name.toUpperCase(Locale.ROOT), 200, "1.00")))
        .andExpect(status().isConflict())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("LOYALTY_TIER_NAME_TAKEN"));
    as("OWNER", tenants.owner(), post(TIERS).content(TIER.formatted(TestData.title(), 100, "1.00")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("LOYALTY_TIER_THRESHOLD_TAKEN"));
  }

  @Test
  void create_outOfRange_isValidationFailed() throws Exception {
    as("OWNER", tenants.owner(), post(TIERS).content(TIER.formatted(" ", -1, "10.50")))
        .andExpect(status().isBadRequest())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.errors.length()").value(3));
  }

  @Test
  void list_lowestThresholdFirst_archivedOnlyWhenAsked() throws Exception {
    String gold = create(tenants.owner(), TestData.title(), 500);
    String bronze = create(tenants.owner(), TestData.title(), 0);
    String old = create(tenants.owner(), TestData.title(), 900);
    as("OWNER", tenants.owner(), delete(TIERS + "/" + old).header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isNoContent());

    as("MANAGER", tenants.owner(), get(TIERS))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.content.length()").value(2))
        .andExpect(jsonPath("$.content[0].id").value(bronze))
        .andExpect(jsonPath("$.content[1].id").value(gold));
    as("MANAGER", tenants.owner(), get(TIERS).param("includeArchived", "true"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content.length()").value(3))
        .andExpect(jsonPath("$.content[2].archivedAt").exists());
    as("MANAGER", tenants.owner(), get(TIERS).param("sort", "name"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void update_movesTheThreshold_andChecksTheVersion() throws Exception {
    String silver = create(tenants.owner(), TestData.title(), 100);
    String name = TestData.title();

    as("OWNER", tenants.owner(), update(silver, "\"0\"", name, 250))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.minPoints").value(250))
        .andExpect(jsonPath("$.name").value(name));
    as("OWNER", tenants.owner(), update(silver, "\"0\"", name, 300))
        .andExpect(status().isPreconditionFailed())
        .andExpect(matchesContract());
    as("OWNER", tenants.owner(), put(TIERS + "/" + silver).content(TIER.formatted(name, 1, "1.00")))
        .andExpect(status().isPreconditionRequired());
    assertThat(auditActions(silver))
        .containsExactly("LOYALTY_TIER_CREATED", "LOYALTY_TIER_UPDATED");
  }

  @Test
  void archive_keepsTheTierReadable_freesItsName_andRefusesChanges() throws Exception {
    String name = TestData.title();
    String tier = create(tenants.owner(), name, 100);

    as("OWNER", tenants.owner(), delete(TIERS + "/" + tier).header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isNoContent());

    as("MANAGER", tenants.owner(), get(TIERS + "/" + tier))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""))
        .andExpect(jsonPath("$.archivedAt").exists());
    as("OWNER", tenants.owner(), update(tier, "\"1\"", name, 100))
        .andExpect(status().isConflict())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("LOYALTY_ARCHIVED"));
    create(tenants.owner(), name, 100);
    assertThat(auditActions(tier)).containsExactly("LOYALTY_TIER_CREATED", "LOYALTY_TIER_ARCHIVED");
  }

  @Test
  void archive_tierNamedAsRewardMinimum_isConflict() throws Exception {
    String tier = create(tenants.owner(), TestData.title(), 100);
    as(
            "OWNER",
            tenants.owner(),
            post("/api/v1/loyalty/rewards")
                .content(
                    """
                    {"name": "%s", "type": "AMOUNT_OFF", "pointsCost": 100,
                     "amountOff": "5.00", "locationIds": [], "active": true,
                     "displayOrder": 0, "minTierId": "%s"}
                    """
                        .formatted(TestData.title(), tier)))
        .andExpect(status().isCreated());

    as("OWNER", tenants.owner(), delete(TIERS + "/" + tier).header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isConflict())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("LOYALTY_TIER_IN_USE"));
    as("MANAGER", tenants.owner(), get(TIERS + "/" + tier))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.archivedAt").doesNotExist());
  }

  @Test
  void tiers_areKeptApartByRestaurant() throws Exception {
    String tier = create(tenants.owner(), TestData.title(), 100);

    as("OWNER", tenants.other(), get(TIERS + "/" + tier))
        .andExpect(status().isNotFound())
        .andExpect(matchesContract());
    as("OWNER", tenants.other(), update(tier, "\"0\"", TestData.title(), 5))
        .andExpect(status().isNotFound());
    as("OWNER", tenants.other(), get(TIERS))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.content").isEmpty());
    // The same threshold is free in another restaurant.
    create(tenants.other(), TestData.title(), 100);
  }

  @Test
  void managerReads_butOnlyOwnersChange() throws Exception {
    String tier = create(tenants.owner(), TestData.title(), 100);

    as("MANAGER", tenants.owner(), get(TIERS + "/" + tier)).andExpect(status().isOk());
    as("MANAGER", tenants.owner(), post(TIERS).content(TIER.formatted(TestData.title(), 5, "1")))
        .andExpect(status().isForbidden());
    as("MANAGER", tenants.owner(), delete(TIERS + "/" + tier).header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isForbidden());
    as("STAFF", tenants.owner(), get(TIERS)).andExpect(status().isForbidden());
  }

  @Test
  void tierChanges_moveMembersInTheBackground_withOneAuditRowEach() throws Exception {
    UUID regular = memberWith(tenants.owner(), 150);
    UUID big = memberWith(tenants.owner(), 600);
    UUID small = memberWith(tenants.owner(), 20);
    // While tiers are off the refresh changes nothing, so turning them on moves everyone once.
    String silver = create(tenants.owner(), TestData.title(), 100);
    String gold = create(tenants.owner(), TestData.title(), 500);
    as(
            "OWNER",
            tenants.owner(),
            put("/api/v1/loyalty/settings").header(HttpHeaders.IF_MATCH, "\"0\"").content(TIERS_ON))
        .andExpect(status().isOk());

    await()
        .atMost(Duration.ofSeconds(30))
        .untilAsserted(() -> {
          assertThat(tierOf(regular)).isEqualTo(silver);
          assertThat(tierOf(big)).isEqualTo(gold);
        });
    assertThat(tierOf(small)).isNull();
    assertThat(changes(big)).containsExactly("QUALIFIED " + gold);

    as("OWNER", tenants.owner(), delete(TIERS + "/" + gold).header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isNoContent());

    await().atMost(Duration.ofSeconds(30)).until(() -> silver.equals(tierOf(big)));
    assertThat(changes(big)).containsExactly("QUALIFIED " + gold, "TIER_REMOVED " + silver);
    as("MANAGER", tenants.owner(), get(TIERS + "/" + silver))
        .andExpect(jsonPath("$.memberCount").value(2));
  }

  @Test
  void archivingTheOnlyTier_movesItsMembersToNoTier_andRecordsEachOnce() throws Exception {
    UUID first = memberWith(tenants.owner(), 150);
    UUID second = memberWith(tenants.owner(), 300);
    String silver = create(tenants.owner(), TestData.title(), 100);
    as(
            "OWNER",
            tenants.owner(),
            put("/api/v1/loyalty/settings").header(HttpHeaders.IF_MATCH, "\"0\"").content(TIERS_ON))
        .andExpect(status().isOk());
    await()
        .atMost(Duration.ofSeconds(30))
        .until(() -> silver.equals(tierOf(first)) && silver.equals(tierOf(second)));

    as(
            "OWNER",
            tenants.owner(),
            delete("%s/%s".formatted(TIERS, silver)).header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isNoContent());

    // One batch moves both members to no tier: the tier ids it writes are null.
    await()
        .atMost(Duration.ofSeconds(30))
        .until(() -> tierOf(first) == null && tierOf(second) == null);
    assertThat(TwoTenants.as(tenants.owner(), refresh::refreshAll)).isZero();
    assertThat(changes(first)).containsExactly("QUALIFIED %s".formatted(silver), "TIER_REMOVED -");
    assertThat(changes(second)).containsExactly("QUALIFIED %s".formatted(silver), "TIER_REMOVED -");
  }

  @Test
  void refreshAll_worksThroughMoreMembersThanOneBatch() throws Exception {
    as(
            "OWNER",
            tenants.owner(),
            put("/api/v1/loyalty/settings").header(HttpHeaders.IF_MATCH, "\"0\"").content(TIERS_ON))
        .andExpect(status().isOk());
    int count = 501;
    bulkMembersWith(tenants.owner(), count, 120);
    String silver = create(tenants.owner(), TestData.title(), 100);

    // The scheduled run may already have moved some or all of them; a direct run finishes the rest
    // and changes nothing twice.
    TwoTenants.as(tenants.owner(), refresh::refreshAll);

    assertThat(
            jdbc.sql(
                    """
                    select count(*) from loyalty_members
                     where tenant_id = :tenant and tier_id = :tier
                    """)
                .param("tenant", tenants.owner().getId())
                .param("tier", UUID.fromString(silver))
                .query(Long.class)
                .single())
        .isEqualTo(count);
    assertThat(TwoTenants.as(tenants.owner(), refresh::refreshAll)).isZero();
  }

  private String create(Tenant tenant, String name, int minPoints) throws Exception {
    return idOf(
        as("OWNER", tenant, post(TIERS).content(TIER.formatted(name, minPoints, "1.00")))
            .andExpect(status().isCreated())
            .andReturn());
  }

  private MockHttpServletRequestBuilder update(
      String id, String ifMatch, String name, int minPoints) {
    return put(TIERS + "/" + id)
        .header(HttpHeaders.IF_MATCH, ifMatch)
        .content(TIER.formatted(name, minPoints, "1.25"));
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

  private List<String> auditActions(String tierId) {
    return jdbc.sql(
            """
            select action from audit_events
             where target_type = 'loyalty_tier' and target_id = :id
             order by created_at, id
            """)
        .param("id", tierId)
        .query(String.class)
        .list();
  }

  private UUID memberWith(Tenant tenant, int points) {
    UUID user = user(tenant);
    return TwoTenants.as(
        tenant,
        () -> {
          UUID member = ledger.memberFor(user).getId();
          ledger.post(LedgerPosting.of(member, Type.EARN, points, Source.ORDER, UUID.randomUUID()));
          return member;
        });
  }

  private void bulkMembersWith(Tenant tenant, int count, int points) {
    jdbc.sql(
            """
            with made as (
              insert into users (id, tenant_id, email, password_hash, name)
              select gen_random_uuid(), :tenant, g || '.' || :email, 'not-a-real-hash', :name
                from generate_series(1, :count) g
              returning id
            ), joined as (
              insert into loyalty_members (id, tenant_id, user_id, balance, lifetime_points)
              select gen_random_uuid(), :tenant, id, :points, :points from made
              returning id
            )
            insert into loyalty_ledger_entries
                (id, tenant_id, member_id, entry_type, points, balance_after, source_type, source_id)
            select gen_random_uuid(), :tenant, id, 'EARN', :points, :points, 'JOB', gen_random_uuid()
              from joined
            """)
        .param("tenant", tenant.getId())
        .param("email", TestData.email())
        .param("name", TestData.fullName())
        .param("count", count)
        .param("points", points)
        .update();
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

  private String tierOf(UUID member) {
    return jdbc.sql("select tier_id::text from loyalty_members where id = :id")
        .param("id", member)
        .query(String.class)
        .list()
        .getFirst();
  }

  private List<String> changes(UUID member) {
    return jdbc.sql(
            """
            select reason || ' ' || coalesce(to_tier_id::text, '-') from loyalty_tier_changes
             where member_id = :id order by created_at, id
            """)
        .param("id", member)
        .query(String.class)
        .list();
  }
}
