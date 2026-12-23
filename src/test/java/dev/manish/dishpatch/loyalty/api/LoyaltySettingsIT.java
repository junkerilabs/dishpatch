package dev.manish.dishpatch.loyalty.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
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
import java.sql.Timestamp;
import java.time.Instant;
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

/**
 * The loyalty settings and numbers through the whole filter chain against Postgres (KAN-126):
 * defaults at version 0, optimistic locking, validation, audit, tenant isolation, and stats from
 * aggregate SQL counted in local days with an inclusive end.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class LoyaltySettingsIT {

  private static final String SETTINGS = "/api/v1/loyalty/settings";
  private static final String STATS = "/api/v1/loyalty/stats";

  private static final String BODY =
      """
      {"enabled": true, "pointsPerDollar": "2.50", "pointsDiscountEnabled": true,
       "redeemPoints": 100, "redeemValue": "5.00", "minRedeemPoints": 200,
       "maxRedeemPercent": 50, "signupBonus": 25, "tiersEnabled": false,
       "tierWindowMonths": 12, "expiryEnabled": true, "expiryMonths": 6,
       "locationIds": %s}
      """;

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private LoyaltyLedger ledger;
  @Autowired private DataSource dataSource;

  private JdbcClient jdbc;
  private TwoTenants tenants;

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
    tenants =
        TwoTenants.create(
            tenantRepository, "lys-%s".formatted(UUID.randomUUID().toString().substring(0, 8)));
  }

  @Test
  void get_beforeAnyChange_readsTheDefaultsAtVersionZero() throws Exception {
    as("MANAGER", tenants.owner(), get(SETTINGS))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
        .andExpect(jsonPath("$.enabled").value(false))
        .andExpect(jsonPath("$.pointsPerDollar").value("1.00"))
        .andExpect(jsonPath("$.redeemValue").value("5.00"))
        .andExpect(jsonPath("$.locationIds").isEmpty())
        .andExpect(jsonPath("$.version").value(0));
  }

  @Test
  void replace_byOwner_savesAuditsAndMovesTheVersion() throws Exception {
    UUID location = TestLocations.insert(jdbc, tenants.owner().getId());

    as("OWNER", tenants.owner(), replace("\"0\"", "[\"%s\"]".formatted(location)))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"1\""));
    as("OWNER", tenants.owner(), replace("\"1\"", "[]"))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.ETAG, "\"2\""));

    as("MANAGER", tenants.owner(), get(SETTINGS))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.ETAG, "\"2\""))
        .andExpect(jsonPath("$.enabled").value(true))
        .andExpect(jsonPath("$.pointsPerDollar").value("2.50"))
        .andExpect(jsonPath("$.minRedeemPoints").value(200))
        .andExpect(jsonPath("$.signupBonus").value(25))
        .andExpect(jsonPath("$.expiryMonths").value(6))
        .andExpect(jsonPath("$.locationIds").isEmpty());
    assertThat(auditActions(tenants.owner()))
        .containsExactly("LOYALTY_SETTINGS_CHANGED", "LOYALTY_SETTINGS_CHANGED");
  }

  @Test
  void replace_locationsOnly_movesTheVersion() throws Exception {
    UUID location = TestLocations.insert(jdbc, tenants.owner().getId());
    as("OWNER", tenants.owner(), replace("\"0\"", "[]")).andExpect(status().isOk());

    as("OWNER", tenants.owner(), replace("\"1\"", "[\"%s\"]".formatted(location)))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.ETAG, "\"2\""))
        .andExpect(jsonPath("$.locationIds[0]").value(location.toString()));
  }

  @Test
  void replace_staleOrMissingIfMatch_isRefused() throws Exception {
    as("OWNER", tenants.owner(), replace("\"0\"", "[]")).andExpect(status().isOk());

    as("OWNER", tenants.owner(), replace("\"0\"", "[]"))
        .andExpect(status().isPreconditionFailed())
        .andExpect(matchesContract());
    as("OWNER", tenants.owner(), put(SETTINGS).content(BODY.formatted("[]")))
        .andExpect(status().isPreconditionRequired())
        .andExpect(matchesContract());
  }

  @Test
  void replace_minimumUnderOneBlockOrOutOfRange_isValidationFailed() throws Exception {
    String body =
        BODY.formatted("[]")
            .replace("\"minRedeemPoints\": 200", "\"minRedeemPoints\": 50")
            .replace("\"2.50\"", "\"1000.01\"")
            .replace("\"maxRedeemPercent\": 50", "\"maxRedeemPercent\": 101");

    as("OWNER", tenants.owner(), put(SETTINGS).header(HttpHeaders.IF_MATCH, "\"0\"").content(body))
        .andExpect(status().isBadRequest())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
        .andExpect(jsonPath("$.errors.length()").value(3));
  }

  @Test
  void replace_locationOfAnotherRestaurant_isRefused() throws Exception {
    UUID theirs = TestLocations.insert(jdbc, tenants.other().getId());

    as("OWNER", tenants.owner(), replace("\"0\"", "[\"%s\"]".formatted(theirs)))
        .andExpect(status().isUnprocessableContent())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("LOYALTY_LOCATION_UNKNOWN"));
  }

  @Test
  void replace_byManager_isForbidden() throws Exception {
    as("MANAGER", tenants.owner(), replace("\"0\"", "[]")).andExpect(status().isForbidden());
    as("STAFF", tenants.owner(), get(SETTINGS)).andExpect(status().isForbidden());
  }

  @Test
  void settings_areKeptApartByRestaurant() throws Exception {
    as("OWNER", tenants.owner(), replace("\"0\"", "[]")).andExpect(status().isOk());

    as("OWNER", tenants.other(), get(SETTINGS))
        .andExpect(status().isOk())
        .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
        .andExpect(jsonPath("$.enabled").value(false));
    assertThat(auditActions(tenants.other())).isEmpty();
  }

  @Test
  void stats_countLocalDaysWithAnInclusiveEnd_andKeepRestaurantsApart() throws Exception {
    UUID member = member(tenants.owner());
    // 2026-12-01 23:30 in New York is already 2026-12-02 in UTC.
    entry(tenants.owner(), member, "EARN", 120, Instant.parse("2026-12-02T04:30:00Z"));
    entry(tenants.owner(), member, "CAMPAIGN_BONUS", 30, Instant.parse("2026-12-02T04:31:00Z"));
    entry(tenants.owner(), member, "REDEEM", -100, Instant.parse("2026-12-03T15:00:00Z"));
    entry(tenants.owner(), member, "ADJUSTMENT", -10, Instant.parse("2026-12-03T16:00:00Z"));
    // A member whose only row takes points away is not an active member.
    entry(
        tenants.owner(),
        member(tenants.owner()),
        "ADJUSTMENT",
        -5,
        Instant.parse("2026-12-03T17:00:00Z"));
    // The last day counts in full.
    entry(tenants.owner(), member, "EXPIRY", -5, Instant.parse("2026-12-04T23:00:00Z"));
    // Outside the period.
    entry(tenants.owner(), member, "EARN", 999, Instant.parse("2026-12-05T06:00:00Z"));
    entry(
        tenants.other(),
        member(tenants.other()),
        "EARN",
        777,
        Instant.parse("2026-12-03T12:00:00Z"));
    TwoTenants.as(
        tenants.owner(),
        () ->
            ledger.post(LedgerPosting.of(member, Type.EARN, 40, Source.ORDER, UUID.randomUUID())));

    as(
            "MANAGER",
            tenants.owner(),
            get(STATS)
                .param("from", "2026-12-01")
                .param("to", "2026-12-04")
                .param("timeZone", "America/New_York"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.issued").value(150))
        .andExpect(jsonPath("$.redeemed").value(100))
        .andExpect(jsonPath("$.adjustedOut").value(15))
        .andExpect(jsonPath("$.expired").value(5))
        .andExpect(jsonPath("$.redemptionRate").value("0.667"))
        .andExpect(jsonPath("$.activeMembers").value(1))
        .andExpect(jsonPath("$.days.length()").value(3))
        .andExpect(jsonPath("$.days[0].date").value("2026-12-01"))
        .andExpect(jsonPath("$.days[0].issued").value(150))
        .andExpect(jsonPath("$.days[2].date").value("2026-12-04"))
        .andExpect(jsonPath("$.membersWithPoints").value(1))
        .andExpect(jsonPath("$.outstandingPoints").value(40))
        .andExpect(jsonPath("$.outstandingValue").value("2.00"))
        .andExpect(jsonPath("$.tiers[0].members").value(1));
  }

  @Test
  void stats_badPeriodOrZone_isBadRequest() throws Exception {
    as("OWNER", tenants.owner(), get(STATS).param("from", "2026-12-05").param("to", "2026-12-04"))
        .andExpect(status().isBadRequest())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("LOYALTY_INVALID_PERIOD"));
    as("OWNER", tenants.owner(), get(STATS).param("from", "2025-01-01").param("to", "2026-12-04"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("LOYALTY_INVALID_PERIOD"));
    as(
            "OWNER",
            tenants.owner(),
            get(STATS)
                .param("from", "2026-12-01")
                .param("to", "2026-12-04")
                .param("timeZone", "Mars/Base"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("LOYALTY_INVALID_PERIOD"));
    as(
            "OWNER",
            tenants.owner(),
            get(STATS).param("from", "+999999999-12-30").param("to", "+999999999-12-31"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("LOYALTY_INVALID_PERIOD"));
  }

  @Test
  void stats_withNothingIssued_leaveTheRateOut() throws Exception {
    as("MANAGER", tenants.owner(), get(STATS).param("from", "2026-12-01").param("to", "2026-12-01"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.issued").value(0))
        .andExpect(jsonPath("$.redemptionRate").doesNotExist())
        .andExpect(jsonPath("$.outstandingValue").value("0.00"))
        .andExpect(jsonPath("$.timeZone").value("UTC"));
  }

  private MockHttpServletRequestBuilder replace(String ifMatch, String locations) {
    return put(SETTINGS).header(HttpHeaders.IF_MATCH, ifMatch).content(BODY.formatted(locations));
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

  private List<String> auditActions(Tenant tenant) {
    return jdbc.sql(
            """
            select action from audit_events
             where tenant_id = :tenant and target_type = 'loyalty_settings'
             order by created_at, id
            """)
        .param("tenant", tenant.getId())
        .query(String.class)
        .list();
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

  /** A ledger row at a set time, written straight to the table: stats only sum the rows. */
  private void entry(Tenant tenant, UUID member, String type, int points, Instant at) {
    jdbc.sql(
            """
            insert into loyalty_ledger_entries
                (id, tenant_id, member_id, entry_type, points, balance_after, source_type,
                 source_id, created_at)
            values (:id, :tenantId, :member, :type, :points, 0, 'JOB', :source, :at)
            """)
        .param("id", UUID.randomUUID())
        .param("tenantId", tenant.getId())
        .param("member", member)
        .param("type", type)
        .param("points", points)
        .param("source", UUID.randomUUID())
        .param("at", Timestamp.from(at))
        .update();
  }
}
