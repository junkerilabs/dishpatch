package dev.manish.dishpatch.loyalty.api;

import static dev.manish.dishpatch.support.OpenApiContract.matchesContract;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.manish.dishpatch.loyalty.application.LoyaltyAdjustments;
import dev.manish.dishpatch.loyalty.application.LoyaltyLedger;
import dev.manish.dishpatch.loyalty.application.TierRefresh;
import dev.manish.dishpatch.loyalty.domain.AdjustmentLimit;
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
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * Loyalty members for staff through the whole filter chain against Postgres (KAN-127): the list
 * with its filters, sorts and cursors, a member's page and history, manual adjustments as audited
 * ledger rows within each role's limit and never below zero, tier overrides with their audit rows,
 * owners and managers only, and each restaurant seeing only its own members.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(PostgresContainerConfiguration.class)
class LoyaltyMemberAdminIT {

  private static final String LOYALTY = "/api/v1/loyalty";
  private static final String MEMBERS = LOYALTY + "/members";
  private static final String PENDING = LOYALTY + "/pending-adjustments";

  private static final String TIERS_ON =
      """
      {"enabled": true, "pointsPerDollar": "1.00", "pointsDiscountEnabled": true,
       "redeemPoints": 100, "redeemValue": "5.00", "minRedeemPoints": 100,
       "maxRedeemPercent": 50, "signupBonus": 0, "tiersEnabled": true,
       "tierWindowMonths": 0, "expiryEnabled": true, "expiryMonths": 12, "locationIds": []}
      """;

  @Autowired private MockMvc mvc;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private AccessTokenIssuer tokens;
  @Autowired private LoyaltyLedger ledger;
  @Autowired private TierRefresh refresh;
  @Autowired private DataSource dataSource;
  @Autowired private JsonMapper json;
  @Autowired private LoyaltyAdjustments adjustments;
  @Autowired private Clock clock;

  private JdbcClient jdbc;
  private TwoTenants tenants;
  private Tenant tenant;
  private UUID owner;
  private UUID manager;

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
    tenants =
        TwoTenants.create(
            tenantRepository, "lma-%s".formatted(UUID.randomUUID().toString().substring(0, 8)));
    tenant = tenants.owner();
    owner = user(tenant, TestData.fullName());
    manager = user(tenant, TestData.fullName());
  }

  @Test
  void list_pagesByCursorInTheSortAskedFor() throws Exception {
    UUID first = member(400);
    UUID second = member(300);
    UUID third = member(200);

    String body =
        staff("MANAGER", get(MEMBERS).param("size", "2"))
            .andExpect(status().isOk())
            .andExpect(matchesContract())
            .andExpect(jsonPath("$.members", hasSize(2)))
            .andExpect(jsonPath("$.members[0].userId").value(first.toString()))
            .andExpect(jsonPath("$.members[0].balance").value(400))
            .andExpect(jsonPath("$.members[0].email").exists())
            .andExpect(jsonPath("$.members[0].joinedAt").exists())
            .andExpect(jsonPath("$.members[0].expiresAt").doesNotExist())
            .andExpect(jsonPath("$.members[1].userId").value(second.toString()))
            .andExpect(jsonPath("$.nextCursor").exists())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String cursor = json.readTree(body).get("nextCursor").asString();

    staff("MANAGER", get(MEMBERS).param("size", "2").param("cursor", cursor))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.members", hasSize(1)))
        .andExpect(jsonPath("$.members[0].userId").value(third.toString()))
        .andExpect(jsonPath("$.nextCursor").doesNotExist());
    staff("MANAGER", get(MEMBERS).param("sort", "balance,asc").param("size", "1"))
        .andExpect(jsonPath("$.members[0].userId").value(third.toString()));
    // A cursor made for one sort is refused for another.
    staff("MANAGER", get(MEMBERS).param("sort", "name,asc").param("cursor", cursor))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("LOYALTY_CURSOR_INVALID"));
    staff("MANAGER", get(MEMBERS).param("sort", "email,asc")).andExpect(status().isBadRequest());
    staff("MANAGER", get(MEMBERS).param("size", "101")).andExpect(status().isBadRequest());
  }

  @Test
  void list_sortsByNameAcrossPages_withoutRegardToCase() throws Exception {
    String suffix = TestData.hex(6);
    UUID bea = memberNamed("bea %s".formatted(suffix), 10);
    UUID ana = memberNamed("Ana %s".formatted(suffix), 10);
    UUID cy = memberNamed("Cy %s".formatted(suffix), 10);

    String body =
        staff("OWNER", get(MEMBERS).param("sort", "name,asc").param("size", "2"))
            .andExpect(jsonPath("$.members[0].userId").value(ana.toString()))
            .andExpect(jsonPath("$.members[1].userId").value(bea.toString()))
            .andReturn()
            .getResponse()
            .getContentAsString();
    String cursor = json.readTree(body).get("nextCursor").asString();

    staff(
            "OWNER",
            get(MEMBERS).param("sort", "name,asc").param("size", "2").param("cursor", cursor))
        .andExpect(jsonPath("$.members", hasSize(1)))
        .andExpect(jsonPath("$.members[0].userId").value(cy.toString()));
  }

  @Test
  void list_filtersByEscapedSearchBalanceAndTier() throws Exception {
    owner(put(LOYALTY + "/settings").header(HttpHeaders.IF_MATCH, "\"0\"").content(TIERS_ON))
        .andExpect(status().isOk());
    final String gold = tier("Gold", 500);
    String token = TestData.hex(8);
    UUID percent = memberNamed("%s 100%% Club".formatted(token), 600);
    final UUID plain = memberNamed("%s 1000 Club".formatted(token), 0);
    final UUID other = member(50);
    TwoTenants.as(tenant, refresh::refreshAll);

    // % and _ match themselves, not any text.
    staff("MANAGER", get(MEMBERS).param("search", "%s 100%%".formatted(token)))
        .andExpect(jsonPath("$.members", hasSize(1)))
        .andExpect(jsonPath("$.members[0].userId").value(percent.toString()));
    staff("MANAGER", get(MEMBERS).param("search", "%s 1_0".formatted(token)))
        .andExpect(jsonPath("$.members").isEmpty());
    staff("MANAGER", get(MEMBERS).param("search", token.toUpperCase(Locale.ROOT)))
        .andExpect(jsonPath("$.members", hasSize(2)));
    staff("MANAGER", get(MEMBERS).param("search", token).param("hasBalance", "false"))
        .andExpect(jsonPath("$.members", hasSize(1)))
        .andExpect(jsonPath("$.members[0].userId").value(plain.toString()));
    staff("MANAGER", get(MEMBERS).param("tierId", gold))
        .andExpect(jsonPath("$.members", hasSize(1)))
        .andExpect(jsonPath("$.members[0].userId").value(percent.toString()))
        .andExpect(jsonPath("$.members[0].tierName").value("Gold"))
        .andExpect(jsonPath("$.members[0].tierOverridden").value(false))
        .andExpect(jsonPath("$.members[0].expiresAt").exists());
    staff("MANAGER", get(MEMBERS).param("withoutTier", "true"))
        .andExpect(jsonPath("$.members", hasSize(2)))
        .andExpect(jsonPath("$.members[?(@.userId == '%s')]".formatted(other)).exists());
    staff("MANAGER", get(MEMBERS).param("withoutTier", "true").param("tierId", gold))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("LOYALTY_INVALID_FILTER"));
  }

  @Test
  void get_showsWhoTheMemberIsTheirStandingAndEtag_and404ForNonMembers() throws Exception {
    String name = TestData.fullName();
    UUID user = memberNamed(name, 250);

    staff("MANAGER", get("%s/%s".formatted(MEMBERS, user)))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, "\"0\""))
        .andExpect(jsonPath("$.userId").value(user.toString()))
        .andExpect(jsonPath("$.name").value(name))
        .andExpect(jsonPath("$.standing.balance").value(250))
        .andExpect(jsonPath("$.standing.status").value("JOINED"))
        .andExpect(jsonPath("$.rewardsRedeemed").value(0))
        .andExpect(jsonPath("$.tierChanges").isEmpty())
        .andExpect(jsonPath("$.tierOverride").doesNotExist());

    staff("MANAGER", get("%s/%s".formatted(MEMBERS, user(tenant, TestData.fullName()))))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("LOYALTY_MEMBER_NOT_FOUND"));
  }

  @Test
  void transactions_showStaffNotes_filterByTypeAndInclusiveDates_andPageByCursor()
      throws Exception {
    // The rows are dated by the clock, so the range spans the days before and after they are
    // written, and a run that crosses midnight still finds all three.
    LocalDate firstDay = LocalDate.now(ZoneOffset.UTC);
    UUID user = member(500);
    owner(post("%s/%s/adjustments".formatted(MEMBERS, user)).content(adjustment(-40, "Late order")))
        .andExpect(status().isOk());
    owner(post("%s/%s/adjustments".formatted(MEMBERS, user)).content(adjustment(15, "Thanks")))
        .andExpect(status().isOk());
    LocalDate today = LocalDate.now(ZoneOffset.UTC);

    String body =
        staff("MANAGER", get("%s/%s/transactions".formatted(MEMBERS, user)).param("size", "2"))
            .andExpect(status().isOk())
            .andExpect(matchesContract())
            .andExpect(jsonPath("$.transactions", hasSize(2)))
            .andExpect(jsonPath("$.transactions[0].type").value("ADJUSTMENT"))
            .andExpect(jsonPath("$.transactions[0].points").value(15))
            .andExpect(jsonPath("$.transactions[0].internalNote").value("Checked by phone"))
            .andExpect(jsonPath("$.transactions[0].createdBy").value(owner.toString()))
            .andExpect(jsonPath("$.transactions[0].createdByName").exists())
            .andExpect(jsonPath("$.transactions[0].member.userId").value(user.toString()))
            .andExpect(jsonPath("$.nextCursor").exists())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String cursor = json.readTree(body).get("nextCursor").asString();

    staff(
            "MANAGER",
            get("%s/%s/transactions".formatted(MEMBERS, user))
                .param("size", "2")
                .param("cursor", cursor))
        .andExpect(jsonPath("$.transactions", hasSize(1)))
        .andExpect(jsonPath("$.transactions[0].type").value("EARN"))
        .andExpect(jsonPath("$.nextCursor").doesNotExist());
    staff("MANAGER", get("%s/%s/transactions".formatted(MEMBERS, user)).param("type", "EARN"))
        .andExpect(jsonPath("$.transactions", hasSize(1)));
    // A date-only "to" includes that whole day.
    staff(
            "MANAGER",
            get("%s/%s/transactions".formatted(MEMBERS, user))
                .param("from", firstDay.toString())
                .param("to", today.toString()))
        .andExpect(jsonPath("$.transactions", hasSize(3)));
    staff(
            "MANAGER",
            get("%s/%s/transactions".formatted(MEMBERS, user))
                .param("to", firstDay.minusDays(1).toString()))
        .andExpect(jsonPath("$.transactions").isEmpty());
    staff(
            "MANAGER",
            get("%s/%s/transactions".formatted(MEMBERS, user))
                .param("from", today.toString())
                .param("to", today.minusDays(1).toString()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("LOYALTY_INVALID_PERIOD"));
    staff("MANAGER", get("%s/%s/transactions".formatted(MEMBERS, UUID.randomUUID())))
        .andExpect(status().isNotFound());
  }

  @Test
  void adjust_postsAuditedLedgerRow_andMakesUserMember() throws Exception {
    UUID user = user(tenant, TestData.fullName());

    owner(
            post("%s/%s/adjustments".formatted(MEMBERS, user))
                .content(adjustment(1000, "Welcome back")))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.points").value(1000))
        .andExpect(jsonPath("$.balanceAfter").value(1000))
        .andExpect(jsonPath("$.reason").value("Welcome back"))
        .andExpect(jsonPath("$.internalNote").value("Checked by phone"));

    Map<String, Object> row =
        jdbc.sql(
                """
                select e.entry_type, e.source_type, e.points, e.created_by, m.balance
                  from loyalty_ledger_entries e
                  join loyalty_members m on m.id = e.member_id
                 where m.tenant_id = :tenantId and m.user_id = :userId
                """)
            .param("tenantId", tenant.getId())
            .param("userId", user)
            .query()
            .singleRow();
    assertThat(row)
        .containsEntry("entry_type", "ADJUSTMENT")
        .containsEntry("source_type", "ADJUSTMENT")
        .containsEntry("points", 1000)
        .containsEntry("created_by", owner)
        .containsEntry("balance", 1000);
    assertThat(auditActions()).containsExactly("LOYALTY_POINTS_ADJUSTED");
    assertThat(auditActors()).containsExactly(owner);
  }

  @Test
  void adjust_overManagerLimits_waitsForOwner_butNotForOwners() throws Exception {
    UUID user = member(0);
    int limit = AdjustmentLimit.MANAGER_POINTS;

    staff(
            "MANAGER",
            post("%s/%s/adjustments".formatted(MEMBERS, user)).content(adjustment(limit, "Sorry")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(limit));
    staff(
            "MANAGER",
            post("%s/%s/adjustments".formatted(MEMBERS, user))
                .content(adjustment(limit + 1, "Sorry")))
        .andExpect(status().isAccepted())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.status").value("PENDING"))
        .andExpect(jsonPath("$.why").value("OVER_ONE_ADJUSTMENT"))
        .andExpect(jsonPath("$.userId").value(user.toString()))
        .andExpect(jsonPath("$.requestedBy").value(manager.toString()));
    owner(post("%s/%s/adjustments".formatted(MEMBERS, user)).content(adjustment(limit + 1, "Gift")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(2 * limit + 1));
    owner(post("%s/%s/adjustments".formatted(MEMBERS, user)).content(adjustment(1_000_001, "Gift")))
        .andExpect(status().isBadRequest());

    assertThat(auditActions())
        .containsExactly(
            "LOYALTY_POINTS_ADJUSTED", "LOYALTY_ADJUSTMENT_REQUESTED", "LOYALTY_POINTS_ADJUSTED");
  }

  @Test
  void adjust_splitIntoSmallOnes_stillStopsAtTheManagersDailyTotal_butRemovalsGoThrough()
      throws Exception {
    UUID first = member(0);
    UUID second = member(0);
    int half = AdjustmentLimit.MANAGER_DAILY_POINTS / 2;

    staff(
            "MANAGER",
            post("%s/%s/adjustments".formatted(MEMBERS, first)).content(adjustment(half, "A")))
        .andExpect(status().isOk());
    staff(
            "MANAGER",
            post("%s/%s/adjustments".formatted(MEMBERS, second)).content(adjustment(half, "B")))
        .andExpect(status().isOk());
    staff(
            "MANAGER",
            post("%s/%s/adjustments".formatted(MEMBERS, first)).content(adjustment(1, "C")))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.why").value("OVER_DAILY_TOTAL"));
    staff(
            "MANAGER",
            post("%s/%s/adjustments".formatted(MEMBERS, second)).content(adjustment(-10, "D")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(half - 10));
    // Another manager has a day total of their own.
    UUID other = user(tenant, TestData.fullName());
    staffIn(
            tenant,
            other,
            "MANAGER",
            post("%s/%s/adjustments".formatted(MEMBERS, first)).content(adjustment(1, "E")))
        .andExpect(status().isOk());

    assertThat(balanceOf(first)).isEqualTo(half + 1);
  }

  @Test
  void pending_requestsReserveTheManagersDailyTotal_untilDeclined_andApprovalCountsOnce()
      throws Exception {
    UUID user = member(0);

    UUID big = request(user, 600, "Big apology");
    staff(
            "MANAGER",
            post("%s/%s/adjustments".formatted(MEMBERS, user)).content(adjustment(500, "More")))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.why").value("OVER_DAILY_TOTAL"));
    owner(post("%s/%s/decline".formatted(PENDING, big))).andExpect(status().isOk());
    staff(
            "MANAGER",
            post("%s/%s/adjustments".formatted(MEMBERS, user)).content(adjustment(400, "Now")))
        .andExpect(status().isOk());

    UUID approved = request(user, 600, "Second apology");
    owner(post("%s/%s/approve".formatted(PENDING, approved))).andExpect(status().isOk());
    // 400 posted by the manager and 600 approved: the day total is full, counted once each.
    staff(
            "MANAGER",
            post("%s/%s/adjustments".formatted(MEMBERS, user)).content(adjustment(1, "One")))
        .andExpect(status().isAccepted())
        .andExpect(jsonPath("$.why").value("OVER_DAILY_TOTAL"));
    assertThat(balanceOf(user)).isEqualTo(1000);
  }

  @Test
  void pending_expiresAfterSevenDays_releasingTheManagersDailyTotal() throws Exception {
    UUID user = member(1000);
    UUID stale = request(user, 600, "Old");
    // A removal waits for an owner too, but reserves nothing of the day total.
    UUID fresh = request(user, -600, "New");
    jdbc.sql(
            """
            update loyalty_pending_adjustments set created_at = :at
             where tenant_id = :tenantId and id = :id
            """)
        .param("at", OffsetDateTime.now(clock).minusDays(8))
        .param("tenantId", tenant.getId())
        .param("id", stale)
        .update();

    assertThat(TwoTenants.as(tenant, () -> adjustments.expireStale(100))).isEqualTo(1);

    owner(post("%s/%s/approve".formatted(PENDING, stale)))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("LOYALTY_PENDING_ADJUSTMENT_DECIDED"));
    owner(get(PENDING))
        .andExpect(jsonPath("$", hasSize(1)))
        .andExpect(jsonPath("$[0].id").value(fresh.toString()));
    staff(
            "MANAGER",
            post("%s/%s/adjustments".formatted(MEMBERS, user)).content(adjustment(500, "Ok")))
        .andExpect(status().isOk());
    assertThat(auditActions()).contains("LOYALTY_ADJUSTMENT_EXPIRED");
  }

  @Test
  void adjust_atTheSameTime_byOneManager_stillStopsAtTheDailyTotal() throws Exception {
    UUID user = member(0);
    int each = AdjustmentLimit.MANAGER_POINTS;
    ExecutorService pool = Executors.newFixedThreadPool(3);
    try {
      List<Future<Integer>> results = new ArrayList<>();
      for (int i = 0; i < 3; i++) {
        results.add(
            pool.submit(() ->
                staff(
                        "MANAGER",
                        post("%s/%s/adjustments".formatted(MEMBERS, user))
                            .content(adjustment(each, "Rush")))
                    .andReturn()
                    .getResponse()
                    .getStatus()));
      }
      List<Integer> statuses = new ArrayList<>();
      for (Future<Integer> result : results) {
        statuses.add(result.get(60, TimeUnit.SECONDS));
      }
      assertThat(statuses).containsExactlyInAnyOrder(200, 200, 202);
    } finally {
      pool.shutdownNow();
    }
    assertThat(balanceOf(user)).isEqualTo(AdjustmentLimit.MANAGER_DAILY_POINTS);
  }

  @Test
  void adjust_ownPoints_isRefusedForEveryone() throws Exception {
    TwoTenants.as(tenant, () -> ledger.memberFor(manager));

    staff(
            "MANAGER",
            post("%s/%s/adjustments".formatted(MEMBERS, manager)).content(adjustment(5, "Me")))
        .andExpect(status().isUnprocessableContent())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.code").value("LOYALTY_ADJUSTMENT_SELF"));
    owner(post("%s/%s/adjustments".formatted(MEMBERS, owner)).content(adjustment(5, "Me")))
        .andExpect(jsonPath("$.code").value("LOYALTY_ADJUSTMENT_SELF"));

    assertThat(balanceOf(manager)).isZero();
    assertThat(auditActions()).isEmpty();
  }

  @Test
  void pending_pageSizeOutOfRange_isRefusedAsInvalid() throws Exception {
    owner(get(PENDING).param("size", "0"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
  }

  @Test
  void pending_ownerApprovesOnce_whichPostsThePointsAsTheOwner_orDeclines() throws Exception {
    UUID user = member(0);
    UUID approved = request(user, 800, "Big apology");
    UUID declined = request(user, 900, "Too generous");

    owner(get(PENDING))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$", hasSize(2)))
        .andExpect(jsonPath("$[0].id").value(approved.toString()));
    staff("MANAGER", post("%s/%s/approve".formatted(PENDING, approved)))
        .andExpect(status().isForbidden());

    owner(post("%s/%s/approve".formatted(PENDING, approved)))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.status").value("APPROVED"))
        .andExpect(jsonPath("$.decidedBy").value(owner.toString()))
        .andExpect(jsonPath("$.entryId").isNotEmpty());
    owner(post("%s/%s/approve".formatted(PENDING, approved)))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("LOYALTY_PENDING_ADJUSTMENT_DECIDED"));
    owner(post("%s/%s/decline".formatted(PENDING, declined)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("DECLINED"));
    owner(post("%s/%s/approve".formatted(PENDING, UUID.randomUUID())))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.code").value("LOYALTY_PENDING_ADJUSTMENT_NOT_FOUND"));

    assertThat(balanceOf(user)).isEqualTo(800);
    assertThat(
            jdbc.sql(
                    """
                    select created_by from loyalty_ledger_entries
                     where tenant_id = :tenantId and entry_type = 'ADJUSTMENT'
                    """)
                .param("tenantId", tenant.getId())
                .query(UUID.class)
                .list())
        .containsExactly(owner);
    owner(get(PENDING)).andExpect(jsonPath("$", hasSize(0)));
    assertThat(auditActions())
        .containsExactly(
            "LOYALTY_ADJUSTMENT_REQUESTED",
            "LOYALTY_ADJUSTMENT_REQUESTED",
            "LOYALTY_POINTS_ADJUSTED",
            "LOYALTY_ADJUSTMENT_APPROVED",
            "LOYALTY_ADJUSTMENT_DECLINED");
  }

  @Test
  void pending_removalNoLongerCovered_isRefusedOnApproval_andStaysWaiting() throws Exception {
    UUID user = member(700);
    UUID removal = request(user, -600, "Wrong order");
    owner(post("%s/%s/adjustments".formatted(MEMBERS, user)).content(adjustment(-200, "Spent")))
        .andExpect(status().isOk());

    owner(post("%s/%s/approve".formatted(PENDING, removal)))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("LOYALTY_INSUFFICIENT_POINTS"));

    assertThat(balanceOf(user)).isEqualTo(500);
    owner(get(PENDING))
        .andExpect(jsonPath("$", hasSize(1)))
        .andExpect(jsonPath("$[0].status").value("PENDING"));
  }

  @Test
  void pending_anOwnerCannotApproveTheirOwnPoints() throws Exception {
    UUID request = request(owner, 800, "For the owner");

    owner(post("%s/%s/approve".formatted(PENDING, request)))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("LOYALTY_ADJUSTMENT_SELF"));

    UUID secondOwner = user(tenant, TestData.fullName());
    staffIn(tenant, secondOwner, "OWNER", post("%s/%s/approve".formatted(PENDING, request)))
        .andExpect(status().isOk());
    assertThat(balanceOf(owner)).isEqualTo(800);
  }

  @Test
  void alerts_onEachOwnerRequest_andEveryTenthAdjustmentByOneManagerPerDay() throws Exception {
    UUID user = member(0);
    for (int i = 0; i < AdjustmentLimit.ALERT_EVERY; i++) {
      staff(
              "MANAGER",
              post("%s/%s/adjustments".formatted(MEMBERS, user)).content(adjustment(1, "Hi")))
          .andExpect(status().isOk());
    }
    assertThat(alerts()).containsExactly(manager.toString());

    UUID big = request(user, 600, "Big");
    assertThat(alerts()).containsExactly(manager.toString(), manager.toString());

    // An owner's approvals count toward their own adjustments in the day.
    for (int i = 1; i < AdjustmentLimit.ALERT_EVERY; i++) {
      owner(post("%s/%s/adjustments".formatted(MEMBERS, user)).content(adjustment(1, "Hi")))
          .andExpect(status().isOk());
    }
    owner(post("%s/%s/approve".formatted(PENDING, big))).andExpect(status().isOk());
    assertThat(alerts()).containsExactly(manager.toString(), manager.toString(), owner.toString());
  }

  private UUID request(UUID user, int points, String reason) throws Exception {
    String body =
        staff(
                "MANAGER",
                post("%s/%s/adjustments".formatted(MEMBERS, user))
                    .content(adjustment(points, reason)))
            .andExpect(status().isAccepted())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return UUID.fromString(json.readTree(body).get("id").asString());
  }

  private int balanceOf(UUID user) {
    return jdbc.sql(
            """
            select coalesce(max(balance), 0) from loyalty_members
             where tenant_id = :tenantId and user_id = :userId
            """)
        .param("tenantId", tenant.getId())
        .param("userId", user)
        .query(Integer.class)
        .single();
  }

  private List<String> alerts() {
    return jdbc.sql(
            """
            select target_id from audit_events
             where tenant_id = :tenantId and action = 'LOYALTY_ADJUSTMENT_ALERT'
               and target_type = 'loyalty_staff'
             order by created_at, id
            """)
        .param("tenantId", tenant.getId())
        .query(String.class)
        .list();
  }

  @Test
  void adjust_neverTakesTheBalanceBelowZero_andRefusesZeroOrNoReason() throws Exception {
    UUID user = member(120);

    owner(
            post("%s/%s/adjustments".formatted(MEMBERS, user))
                .content(adjustment(-121, "Correction")))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("LOYALTY_INSUFFICIENT_POINTS"))
        .andExpect(jsonPath("$.detail").value("Can't remove 121 points; the balance is 120."));
    owner(
            post("%s/%s/adjustments".formatted(MEMBERS, user))
                .content(adjustment(-120, "Correction")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.balanceAfter").value(0));
    owner(post("%s/%s/adjustments".formatted(MEMBERS, user)).content(adjustment(0, "Nothing")))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    owner(post("%s/%s/adjustments".formatted(MEMBERS, user)).content(adjustment(10, " ")))
        .andExpect(status().isBadRequest());
    owner(
            post("%s/%s/adjustments".formatted(MEMBERS, UUID.randomUUID()))
                .content(adjustment(10, "Who")))
        .andExpect(status().isNotFound());

    assertThat(auditActions()).containsExactly("LOYALTY_POINTS_ADJUSTED");
  }

  @Test
  void tierOverride_setAndClear_needTheEtag_areRecordedAndAudited() throws Exception {
    owner(put(LOYALTY + "/settings").header(HttpHeaders.IF_MATCH, "\"0\"").content(TIERS_ON))
        .andExpect(status().isOk());
    String gold = tier("Gold", 500);
    String platinum = tier("Platinum", 1000);
    UUID user = member(600);
    // Settle the background refresh the new tiers scheduled, so the version stays put.
    TwoTenants.as(tenant, refresh::refreshAll);
    long version = version(user);
    String until =
        Instant.now()
            .plus(30, ChronoUnit.DAYS)
            .truncatedTo(ChronoUnit.SECONDS)
            .plusMillis(123)
            .toString();

    owner(override(user, etag(version + 1), platinum, until))
        .andExpect(status().isPreconditionFailed());
    owner(override(user, etag(version), platinum, until))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(header().string(HttpHeaders.ETAG, etag(version + 1)))
        .andExpect(jsonPath("$.standing.tier.id").value(platinum))
        .andExpect(jsonPath("$.tierOverride.tierId").value(platinum))
        .andExpect(jsonPath("$.tierOverride.tierName").value("Platinum"))
        .andExpect(jsonPath("$.tierOverride.until").value(until))
        .andExpect(jsonPath("$.tierOverride.inForce").value(true))
        .andExpect(jsonPath("$.tierChanges[0].reason").value("OVERRIDE_SET"))
        .andExpect(jsonPath("$.tierChanges[0].fromTierId").value(gold))
        .andExpect(jsonPath("$.tierChanges[0].toTierId").value(platinum))
        .andExpect(jsonPath("$.tierChanges[0].note").value("VIP guest"))
        .andExpect(jsonPath("$.tierChanges[0].createdBy").value(owner.toString()));
    staff("MANAGER", get(MEMBERS).param("tierId", platinum))
        .andExpect(jsonPath("$.members[0].tierOverridden").value(true));

    owner(delete("%s/%s/tier-override".formatted(MEMBERS, user)).param("note", "Season over"))
        .andExpect(status().isPreconditionRequired());
    owner(
            delete("%s/%s/tier-override".formatted(MEMBERS, user))
                .header(HttpHeaders.IF_MATCH, etag(version + 1))
                .param("note", "Season over"))
        .andExpect(status().isNoContent());
    staff("MANAGER", get("%s/%s".formatted(MEMBERS, user)))
        .andExpect(header().string(HttpHeaders.ETAG, etag(version + 2)))
        .andExpect(jsonPath("$.standing.tier.id").value(gold))
        .andExpect(jsonPath("$.tierOverride").doesNotExist())
        .andExpect(jsonPath("$.tierChanges[0].reason").value("OVERRIDE_CLEARED"))
        .andExpect(jsonPath("$.tierChanges[0].fromTierId").value(platinum))
        .andExpect(jsonPath("$.tierChanges[0].toTierId").value(gold))
        .andExpect(jsonPath("$.tierChanges[0].note").value("Season over"));

    assertThat(auditActions())
        .containsExactly("LOYALTY_TIER_OVERRIDE_SET", "LOYALTY_TIER_OVERRIDE_CLEARED");
  }

  @Test
  void tierOverride_needsActiveTierFutureEndAndOwner() throws Exception {
    String gold = tier("Gold", 500);
    String archived = tier("Bronze", 100);
    owner(delete("%s/tiers/%s".formatted(LOYALTY, archived)).header(HttpHeaders.IF_MATCH, "\"0\""))
        .andExpect(status().isNoContent());
    UUID user = member(10);
    String past = Instant.now().minus(1, ChronoUnit.HOURS).toString();

    owner(override(user, "\"0\"", archived, null))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("LOYALTY_TIER_UNKNOWN"));
    owner(override(user, "\"0\"", UUID.randomUUID().toString(), null))
        .andExpect(jsonPath("$.code").value("LOYALTY_TIER_UNKNOWN"));
    owner(override(user, "\"0\"", gold, past))
        .andExpect(status().isUnprocessableContent())
        .andExpect(jsonPath("$.code").value("LOYALTY_OVERRIDE_END_PAST"));
    staff("MANAGER", override(user, "\"0\"", gold, null)).andExpect(status().isForbidden());
    owner(override(UUID.randomUUID(), "\"0\"", gold, null)).andExpect(status().isNotFound());

    assertThat(auditActions()).isEmpty();
  }

  @Test
  void members_areForOwnersAndManagersOnly_andKeptApartByRestaurant() throws Exception {
    UUID user = member(80);

    mvc.perform(get(MEMBERS).header("X-Tenant", tenant.getSlug()))
        .andExpect(status().isUnauthorized());
    staff("STAFF", get(MEMBERS)).andExpect(status().isForbidden());
    staff("STAFF", post("%s/%s/adjustments".formatted(MEMBERS, user)).content(adjustment(5, "Hi")))
        .andExpect(status().isForbidden());

    Tenant other = tenants.other();
    UUID otherOwner = user(other, TestData.fullName());
    staffIn(other, otherOwner, "OWNER", get("%s/%s".formatted(MEMBERS, user)))
        .andExpect(status().isNotFound());
    staffIn(other, otherOwner, "OWNER", get(MEMBERS))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.members").isEmpty());
    staffIn(
            other,
            otherOwner,
            "OWNER",
            post("%s/%s/adjustments".formatted(MEMBERS, user)).content(adjustment(5, "Hi")))
        .andExpect(status().isNotFound());
  }

  @Test
  void list_keepsDisabledAccountsMarked_showsChangedDetails_andUsersWithPointsStay()
      throws Exception {
    String token = TestData.hex(8);
    UUID active = memberNamed("%s Avery".formatted(token), 10);
    UUID disabled = memberNamed("%s Dana".formatted(token), 20);
    UUID erased = memberNamed("%s Erin".formatted(token), 30);
    jdbc.sql("update users set status = 'DISABLED' where id = :id").param("id", disabled).update();
    // What an anonymization does to the user: the view and the list follow it.
    jdbc.sql("update users set name = :name, email = :email where id = :id")
        .param("id", erased)
        .param("name", "%s Former customer".formatted(token))
        .param("email", "erased-%s@example.invalid".formatted(token))
        .update();

    staff("MANAGER", get(MEMBERS).param("search", token).param("sort", "name,asc"))
        .andExpect(status().isOk())
        .andExpect(matchesContract())
        .andExpect(jsonPath("$.members", hasSize(3)))
        .andExpect(jsonPath("$.members[0].userId").value(active.toString()))
        .andExpect(jsonPath("$.members[0].accountActive").value(true))
        .andExpect(jsonPath("$.members[1].userId").value(disabled.toString()))
        .andExpect(jsonPath("$.members[1].accountActive").value(false))
        .andExpect(jsonPath("$.members[1].balance").value(20))
        .andExpect(jsonPath("$.members[2].userId").value(erased.toString()))
        .andExpect(jsonPath("$.members[2].name").value("%s Former customer".formatted(token)));
    staff("MANAGER", get("%s/%s".formatted(MEMBERS, disabled)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.accountActive").value(false));

    // A member's user can't be deleted, so the list never loses a balance it still owes.
    assertThatThrownBy(
            () -> jdbc.sql("delete from users where id = :id").param("id", active).update())
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void search_neverFindsAnotherRestaurantsMembers() throws Exception {
    String token = TestData.hex(8);
    memberNamed("%s Sam".formatted(token), 40);
    Tenant other = tenants.other();
    UUID otherOwner = user(other, "%s Other owner".formatted(token));

    staffIn(other, otherOwner, "OWNER", get(MEMBERS).param("search", token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.members").isEmpty());
    staff("OWNER", get(MEMBERS).param("search", token))
        .andExpect(jsonPath("$.members", hasSize(1)));
  }

  private MockHttpServletRequestBuilder override(
      UUID user, String etag, String tierId, String until) {
    return put("%s/%s/tier-override".formatted(MEMBERS, user))
        .header(HttpHeaders.IF_MATCH, etag)
        .content(
            """
            {"tierId": "%s", "until": %s, "note": "VIP guest"}
            """
                .formatted(tierId, until == null ? "null" : "\"%s\"".formatted(until)));
  }

  private long version(UUID user) throws Exception {
    String etag =
        staff("MANAGER", get("%s/%s".formatted(MEMBERS, user)))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getHeader(HttpHeaders.ETAG);
    return Long.parseLong(etag.replace("\"", ""));
  }

  private static String etag(long version) {
    return "\"%d\"".formatted(version);
  }

  private static String adjustment(int points, String reason) {
    String body =
        """
        {"points": %d, "reason": "%s", "internalNote": "Checked by phone"}
        """;
    return body.formatted(points, reason);
  }

  private String tier(String name, int minPoints) throws Exception {
    String body =
        owner(
                post(LOYALTY + "/tiers")
                    .content(
                        """
                        {"name": "%s", "minPoints": %d, "earnMultiplier": "1.50", "active": true}
                        """
                            .formatted(name, minPoints)))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getContentAsString();
    return json.readTree(body).get("id").asString();
  }

  private UUID member(int points) {
    return memberNamed(TestData.fullName(), points);
  }

  private UUID memberNamed(String name, int points) {
    UUID user = user(tenant, name);
    TwoTenants.as(
        tenant,
        () -> {
          UUID member = ledger.memberFor(user).getId();
          return points == 0
              ? null
              : ledger.post(
                  LedgerPosting.of(member, Type.EARN, points, Source.ORDER, UUID.randomUUID()));
        });
    return user;
  }

  private List<String> auditActions() {
    return jdbc.sql(
            """
            select action from audit_events
             where tenant_id = :tenantId and target_type = 'loyalty_member'
               and action <> 'LOYALTY_MEMBER_JOINED'
             order by created_at, id
            """)
        .param("tenantId", tenant.getId())
        .query(String.class)
        .list();
  }

  private List<UUID> auditActors() {
    return jdbc.sql(
            """
            select actor_id from audit_events
             where tenant_id = :tenantId and target_type = 'loyalty_member'
             order by created_at, id
            """)
        .param("tenantId", tenant.getId())
        .query(UUID.class)
        .list();
  }

  private ResultActions owner(MockHttpServletRequestBuilder request) throws Exception {
    return staffIn(tenant, owner, "OWNER", request);
  }

  private ResultActions staff(String role, MockHttpServletRequestBuilder request) throws Exception {
    return staffIn(tenant, "OWNER".equals(role) ? owner : manager, role, request);
  }

  private ResultActions staffIn(
      Tenant in, UUID user, String role, MockHttpServletRequestBuilder request) throws Exception {
    String token =
        tokens.issueForTenant(TokenAudience.STAFF, user, in.getId(), List.of(role), true).value();
    return mvc.perform(
        request
            .header("X-Tenant", in.getSlug())
            .header(HttpHeaders.AUTHORIZATION, "Bearer %s".formatted(token))
            .contentType(MediaType.APPLICATION_JSON)
            .with(csrf()));
  }

  private UUID user(Tenant owner, String name) {
    UUID user = UUID.randomUUID();
    jdbc.sql(
            """
            insert into users (id, tenant_id, email, password_hash, name)
            values (:id, :tenantId, :email, 'not-a-real-hash', :name)
            """)
        .param("id", user)
        .param("tenantId", owner.getId())
        .param("email", TestData.email())
        .param("name", name)
        .update();
    return user;
  }
}
