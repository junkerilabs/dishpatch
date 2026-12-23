package dev.manish.dishpatch.loyalty.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.loyalty.application.LoyaltyLedger;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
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
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.OffsetDateTime;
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
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * The staff ledger and redemption lists and the CSV exports through the whole filter chain against
 * Postgres (KAN-128): every member's rows newest first with filters and cursors, redemptions with
 * whether each was given back, exports that are streamed, formula-safe and audited, and each
 * restaurant seeing only its own rows.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class LoyaltyLedgerListsIT {

  private static final String LOYALTY = "/api/v1/loyalty";

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private LoyaltyLedger ledger;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;
  @Autowired private Clock clock;

  private JdbcClient jdbc;
  private TwoTenants tenants;
  private Tenant tenant;
  private UUID owner;
  private UUID manager;
  private String token;

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
    tenants =
        TwoTenants.create(
            tenantRepository, "lll-%s".formatted(UUID.randomUUID().toString().substring(0, 8)));
    tenant = tenants.owner();
    owner = user(tenant, TestData.fullName());
    manager = user(tenant, TestData.fullName());
    token = TestData.hex(8);
  }

  @Test
  void transactions_listEveryMembersRowsNewestFirst_withFiltersAndCursor() throws Exception {
    UUID ana = user(tenant, "Ana %s".formatted(token));
    UUID bo = user(tenant, TestData.fullName());
    give(ana, Type.EARN, 100);
    give(bo, Type.EARN, 50);
    owner(
            post("%s/members/%s/adjustments".formatted(LOYALTY, ana))
                .content(
                    """
                    {"points": 20, "reason": "Sorry", "internalNote": "Cold food"}
                    """))
        .andExpect(status().isOk());

    String body =
        staff(get(LOYALTY + "/transactions").param("size", "2"))
            .andExpect(status().isOk())
            .andExpect(matchesContract())
            .andExpect(jsonPath("$.transactions", hasSize(2)))
            .andExpect(jsonPath("$.transactions[0].type").value("ADJUSTMENT"))
            .andExpect(jsonPath("$.transactions[0].internalNote").value("Cold food"))
            .andExpect(jsonPath("$.transactions[0].member.userId").value(ana.toString()))
            .andExpect(jsonPath("$.transactions[1].member.userId").value(bo.toString()))
            .andReturn()
            .getResponse()
            .getContentAsString();
    String cursor = json.readTree(body).get("nextCursor").asString();

    staff(get(LOYALTY + "/transactions").param("size", "2").param("cursor", cursor))
        .andExpect(jsonPath("$.transactions", hasSize(1)))
        .andExpect(jsonPath("$.transactions[0].member.userId").value(ana.toString()))
        .andExpect(jsonPath("$.nextCursor").doesNotExist());
    staff(get(LOYALTY + "/transactions").param("search", token.toUpperCase(Locale.ROOT)))
        .andExpect(jsonPath("$.transactions", hasSize(2)));
    staff(get(LOYALTY + "/transactions").param("userId", bo.toString()))
        .andExpect(jsonPath("$.transactions", hasSize(1)));
    staff(get(LOYALTY + "/transactions").param("type", "EARN"))
        .andExpect(jsonPath("$.transactions", hasSize(2)));
    staff(get(LOYALTY + "/transactions").param("userId", owner.toString()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.transactions").isEmpty());
    staff(get(LOYALTY + "/transactions").param("timeZone", "Mars/Olympus"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("LOYALTY_INVALID_PERIOD"));
  }

  @Test
  void redemptions_showRewardsAndPayWithPoints_leavingOutThoseGivenBackUnlessAsked()
      throws Exception {
    String reward = reward();
    UUID ana = user(tenant, TestData.fullName());
    give(ana, Type.EARN, 500);
    LedgerEntry onReward = redeem(ana, 100, UUID.fromString(reward));
    LedgerEntry withPoints = redeem(ana, 200, null);
    TwoTenants.as(
        tenant,
        () ->
            ledger.post(
                LedgerPosting.of(
                        withPoints.getMemberId(),
                        Type.REDEEM_REVERSAL,
                        200,
                        Source.ORDER,
                        withPoints.key().sourceId())
                    .reversing(withPoints.getId())));

    staff(get(LOYALTY + "/redemptions"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.redemptions", hasSize(1)))
        .andExpect(jsonPath("$.redemptions[0].id").value(onReward.getId().toString()))
        .andExpect(jsonPath("$.redemptions[0].kind").value("REWARD"))
        .andExpect(jsonPath("$.redemptions[0].rewardId").value(reward))
        .andExpect(jsonPath("$.redemptions[0].rewardName").exists())
        .andExpect(jsonPath("$.redemptions[0].pointsSpent").value(100))
        .andExpect(jsonPath("$.redemptions[0].reversedAt").doesNotExist());
    staff(get(LOYALTY + "/redemptions").param("includeReversed", "true"))
        .andExpect(jsonPath("$.redemptions", hasSize(2)))
        .andExpect(jsonPath("$.redemptions[0].kind").value("POINTS"))
        .andExpect(jsonPath("$.redemptions[0].reversedAt").exists());
    staff(get(LOYALTY + "/redemptions").param("includeReversed", "true").param("kind", "POINTS"))
        .andExpect(jsonPath("$.redemptions", hasSize(1)));
    staff(get(LOYALTY + "/redemptions").param("rewardId", reward))
        .andExpect(jsonPath("$.redemptions", hasSize(1)));
    staff(get(LOYALTY + "/redemptions").param("kind", "SOMETHING"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void transactionExport_isStreamedFormulaSafeAndAudited() throws Exception {
    UUID bo = user(tenant, "=HYPERLINK(%s)".formatted(token));
    give(bo, Type.EARN, 75);

    MvcResult started =
        owner(get(LOYALTY + "/transactions/export"))
            .andExpect(request().asyncStarted())
            .andReturn();
    MvcResult done =
        mvc.perform(asyncDispatch(started))
            .andExpect(status().isOk())
            .andExpect(matchesContract())
            .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "text/csv;charset=UTF-8"))
            .andExpect(
                header()
                    .string(
                        HttpHeaders.CONTENT_DISPOSITION,
                        matchesPattern(
                            "attachment; filename=\"loyalty-transactions-\\d{4}-\\d{2}-\\d{2}"
                                .concat("\\.csv\""))))
            .andReturn();
    List<String> lines = lines(done);

    assertThat(lines.get(0))
        .isEqualTo(
            "Date,Member,Email,Type,Points,Balance after,Order,Campaign,Reward,Reason,"
                .concat("Internal note,By"));
    assertThat(lines).hasSize(2);
    assertThat(lines.get(1))
        .contains(",'=HYPERLINK(%s),".formatted(token))
        .contains(",EARN,75,75,");
    assertThat(auditActions()).containsExactly("LOYALTY_TRANSACTIONS_EXPORTED");
  }

  @Test
  void transactionExport_readsInBatches_keepingEveryRowInOrder() throws Exception {
    // More rows than one database fetch, so the export reads through the cursor more than once.
    int rows = 1_201;
    UUID cy = user(tenant, TestData.fullName());
    earnOnePointEach(cy, rows);

    List<String> lines = lines(export(get(LOYALTY + "/transactions/export")));

    assertThat(lines).hasSize(rows + 1);
    assertThat(lines.get(1)).contains(",EARN,1,%d,".formatted(rows));
    assertThat(lines.get(rows)).contains(",EARN,1,1,");
  }

  @Test
  void memberAndRedemptionExports_followTheirFilters_andStayInTheirRestaurant() throws Exception {
    UUID ana = user(tenant, "Ana %s".formatted(token));
    UUID cy = user(tenant, "Cy %s".formatted(token));
    give(cy, Type.EARN, 300);
    give(ana, Type.EARN, 900);
    redeem(ana, 100, null);

    List<String> members =
        lines(export(get(LOYALTY + "/members/export").param("sort", "name,asc")));
    assertThat(members.get(0))
        .isEqualTo(
            "Member ID,Name,Email,Tier,Balance,Points owed,Lifetime points,Last activity,"
                .concat("Points expire,Joined,Left"));
    assertThat(members).hasSize(3);
    assertThat(members.get(1)).startsWith(ana.toString()).contains(",800,0,900,");
    assertThat(members.get(2)).startsWith(cy.toString());

    List<String> redemptions = lines(export(get(LOYALTY + "/redemptions/export")));
    assertThat(redemptions.get(0))
        .isEqualTo("Date,Member,Email,Redeemed,Points spent,Order,Reversed at");
    assertThat(redemptions).hasSize(2);
    assertThat(redemptions.get(1)).contains(",Pay with points,100,");

    owner(
            get(LOYALTY + "/members/export")
                .param("tierId", UUID.randomUUID().toString())
                .param("withoutTier", "true"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("LOYALTY_INVALID_FILTER"));
    owner(
            get(LOYALTY + "/redemptions/export")
                .param("from", "2026-12-02")
                .param("to", "2026-12-01"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("LOYALTY_INVALID_PERIOD"));
    assertThat(auditActions())
        .containsExactly("LOYALTY_MEMBERS_EXPORTED", "LOYALTY_REDEMPTIONS_EXPORTED");

    Tenant other = tenants.other();
    UUID otherOwner = user(other, TestData.fullName());
    MvcResult started =
        staffIn(other, otherOwner, "OWNER", get(LOYALTY + "/members/export"))
            .andExpect(request().asyncStarted())
            .andReturn();
    assertThat(lines(mvc.perform(asyncDispatch(started)).andReturn())).hasSize(1);
  }

  @Test
  void exports_areOwnerOnly_andManagerReadsMaskEmailsEverywhere() throws Exception {
    mvc.perform(get(LOYALTY + "/transactions/export").header("X-Tenant", tenant.getSlug()))
        .andExpect(status().isUnauthorized());
    staffIn(tenant, manager, "STAFF", get(LOYALTY + "/transactions/export"))
        .andExpect(status().isForbidden());
    staffIn(tenant, manager, "STAFF", get(LOYALTY + "/redemptions"))
        .andExpect(status().isForbidden());
    staffIn(tenant, manager, "STAFF", get(LOYALTY + "/members/export"))
        .andExpect(status().isForbidden());
    // A manager may read the lists, but may not export member PII (KAN-262).
    staff(get(LOYALTY + "/members/export")).andExpect(status().isForbidden());
    staff(get(LOYALTY + "/transactions/export")).andExpect(status().isForbidden());
    staff(get(LOYALTY + "/redemptions/export")).andExpect(status().isForbidden());
    UUID ana = user(tenant, "Ana %s".formatted(token));
    give(ana, Type.EARN, 10);
    redeem(ana, 5, null);
    // Every manager-readable surface masks the address (KAN-262): the list, the member page,
    // both transaction lists and the redemptions.
    staff(get(LOYALTY + "/members"))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.members[0].email").value(org.hamcrest.Matchers.containsString("***@")));
    staff(get("%s/members/%s".formatted(LOYALTY, ana)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.email").value(org.hamcrest.Matchers.containsString("***@")));
    staff(get("%s/members/%s/transactions".formatted(LOYALTY, ana)))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.transactions[0].member.email")
                .value(org.hamcrest.Matchers.containsString("***@")));
    staff(get(LOYALTY + "/transactions"))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.transactions[0].member.email")
                .value(org.hamcrest.Matchers.containsString("***@")));
    staff(get(LOYALTY + "/redemptions"))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.redemptions[0].member.email")
                .value(org.hamcrest.Matchers.containsString("***@")));
    // Owners still see the full address on the same surfaces.
    owner(get(LOYALTY + "/members"))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.members[0].email")
                .value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("***"))));
    owner(get("%s/members/%s".formatted(LOYALTY, ana)))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.email")
                .value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("***"))));
    owner(get(LOYALTY + "/transactions"))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.transactions[0].member.email")
                .value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("***"))));
    owner(get(LOYALTY + "/redemptions"))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.redemptions[0].member.email")
                .value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("***"))));
    assertThat(auditActions()).isEmpty();
  }

  private MvcResult export(MockHttpServletRequestBuilder request) throws Exception {
    MvcResult started = owner(request).andExpect(request().asyncStarted()).andReturn();
    return mvc.perform(asyncDispatch(started))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andReturn();
  }

  private static List<String> lines(MvcResult result) throws Exception {
    return result.getResponse().getContentAsString(StandardCharsets.UTF_8).lines().toList();
  }

  private String reward() throws Exception {
    String body =
        owner(
                post(LOYALTY + "/rewards")
                    .content(
                        """
                        {"name": "%s", "type": "AMOUNT_OFF", "pointsCost": 100,
                         "amountOff": "5.00", "locationIds": [], "active": true,
                         "displayOrder": 0}
                        """
                            .formatted(TestData.title())))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return json.readTree(body).get("id").asString();
  }

  private LedgerEntry give(UUID user, Type type, int points) {
    return TwoTenants.as(
        tenant,
        () ->
            ledger.post(
                LedgerPosting.of(
                    ledger.memberFor(user).getId(),
                    type,
                    points,
                    Source.ORDER,
                    UUID.randomUUID())));
  }

  /**
   * Writes many one-point earns for a member in one batch, a second apart and each with its running
   * balance, as posting them one by one would; the batch keeps the test fast on a remote database.
   */
  private void earnOnePointEach(UUID user, int rows) {
    UUID member = TwoTenants.as(tenant, () -> ledger.memberFor(user).getId());
    OffsetDateTime first = OffsetDateTime.now(clock).minusDays(1);
    MapSqlParameterSource[] batch = new MapSqlParameterSource[rows];
    for (int i = 0; i < rows; i++) {
      batch[i] =
          new MapSqlParameterSource()
              .addValue("id", UUID.randomUUID())
              .addValue("tenant", tenant.getId())
              .addValue("member", member)
              .addValue("balance", i + 1)
              .addValue("source", UUID.randomUUID())
              .addValue("at", first.plusSeconds(i));
    }
    NamedParameterJdbcTemplate template = new NamedParameterJdbcTemplate(dataSource);
    template.batchUpdate(
        """
        insert into loyalty_ledger_entries
            (id, tenant_id, member_id, entry_type, points, balance_after, source_type, source_id,
             created_at, updated_at)
        values (:id, :tenant, :member, 'EARN', 1, :balance, 'ORDER', :source, :at, :at)
        """,
        batch);
    jdbc.sql(
            """
            update loyalty_members set balance = :balance, lifetime_points = :balance
             where tenant_id = :tenant and id = :id
            """)
        .param("balance", rows)
        .param("tenant", tenant.getId())
        .param("id", member)
        .update();
  }

  private LedgerEntry redeem(UUID user, int points, UUID rewardId) {
    return TwoTenants.as(
        tenant,
        () -> {
          LedgerPosting posting =
              LedgerPosting.of(
                  ledger.memberFor(user).getId(),
                  Type.REDEEM,
                  -points,
                  Source.ORDER,
                  UUID.randomUUID());
          return ledger.post(rewardId == null ? posting : posting.withReward(rewardId));
        });
  }

  private List<String> auditActions() {
    return jdbc.sql(
            """
            select action from audit_events
             where tenant_id = :tenantId and action like 'LOYALTY\\_%\\_EXPORTED'
             order by created_at, id
            """)
        .param("tenantId", tenant.getId())
        .query(String.class)
        .list();
  }

  private ResultActions owner(MockHttpServletRequestBuilder request) throws Exception {
    return staffIn(tenant, owner, "OWNER", request);
  }

  private ResultActions staff(MockHttpServletRequestBuilder request) throws Exception {
    return staffIn(tenant, manager, "MANAGER", request);
  }

  private ResultActions staffIn(
      Tenant in, UUID user, String role, MockHttpServletRequestBuilder request) throws Exception {
    String access =
        tokens.issueForTenant(TokenAudience.STAFF, user, in.getId(), List.of(role), true).value();
    return mvc.perform(
        request
            .header("X-Tenant", in.getSlug())
            .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(access))
            .contentType(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  private UUID user(Tenant in, String name) {
    UUID user = UUID.randomUUID();
    jdbc.sql(
            """
            insert into users (id, tenant_id, email, password_hash, name)
            values (:id, :tenantId, :email, 'not-a-real-hash', :name)
            """)
        .param("id", user)
        .param("tenantId", in.getId())
        .param("email", TestData.email())
        .param("name", name)
        .update();
    return user;
  }
}
