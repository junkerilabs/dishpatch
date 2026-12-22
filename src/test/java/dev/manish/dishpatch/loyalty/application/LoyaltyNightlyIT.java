package dev.manish.dishpatch.loyalty.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;

import dev.manish.dishpatch.loyalty.application.LoyaltyNightly.Summary;
import dev.manish.dishpatch.loyalty.domain.Campaign;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.LedgerPosting;
import dev.manish.dishpatch.loyalty.domain.LoyaltyCampaign;
import dev.manish.dishpatch.loyalty.domain.ProgramTerms;
import dev.manish.dishpatch.loyalty.infrastructure.NightlyMembers;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.MonthDay;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * The nightly loyalty run against the real schema (KAN-132): idle balances expire once per day,
 * ended tier overrides are cleared and recorded, birthday bonuses are paid once per campaign and
 * year (February 29 birthdays on February 28 in other years) but not for a birthday just set, to a
 * member who left or below the campaign's tier, nothing but the balance check runs while the
 * program is off, and a balance that differs from the ledger is reported.
 *
 * <p>Times are moved by writing the member rows, as the run reads them. Ledger rows cannot be
 * deleted, so each test leaves its own tenant behind, named uniquely.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class LoyaltyNightlyIT {

  private static final int EXPIRY_MONTHS = 6;

  /** A fixed day for birthdays, so a test run near the end of a year reads the same. */
  private static final LocalDate DAY = LocalDate.of(2027, 6, 10);

  private static final ProgramTerms TERMS =
      new ProgramTerms(
          BigDecimal.ONE,
          true,
          100,
          new BigDecimal("5.00"),
          100,
          50,
          true,
          12,
          true,
          EXPIRY_MONTHS);

  @Autowired private LoyaltyNightly nightly;
  @Autowired private LoyaltyProgramSettings settings;
  @Autowired private LoyaltyTiers tiers;
  @Autowired private LoyaltyCampaigns campaigns;
  @Autowired private LoyaltyMembership membership;
  @Autowired private LoyaltyLedger ledger;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private DataSource dataSource;
  @MockitoSpyBean private NightlyMembers nightlyMembers;

  private JdbcClient jdbc;
  private Tenant tenant;
  private LocalDate today;

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
    tenant = TwoTenants.create(tenantRepository, "lyn-%s".formatted(TestData.hex(8))).owner();
    today = LocalDate.now(ZoneOffset.UTC);
    program(true);
  }

  @Test
  void expiry_takesWholeIdleBalances_oncePerDay_andKeepsActiveOnes() {
    UUID idle = member();
    give(idle, 300);
    lastActivity(idle, now().minus(EXPIRY_MONTHS * 31L + 1, ChronoUnit.DAYS));
    UUID active = member();
    give(active, 200);
    lastActivity(active, now().minus(30, ChronoUnit.DAYS));

    Summary first = run(today);
    Summary again = run(today);

    assertThat(first.expired()).isEqualTo(1);
    assertThat(again.expired()).isZero();
    assertThat(balance(idle)).isZero();
    assertThat(balance(active)).isEqualTo(200);
    assertThat(rows(idle, "EXPIRY")).containsExactly(-300);
    assertThat(reason(idle, "EXPIRY"))
        .isEqualTo("Points expired after %d months without activity".formatted(EXPIRY_MONTHS));
  }

  @Test
  void membersChangedOnTheSameDay_eachGetTheirOwnRow() {
    final UUID campaign = birthdayCampaign(25, null);
    UUID firstIdle = member();
    give(firstIdle, 120);
    lastActivity(firstIdle, now().minus(EXPIRY_MONTHS * 31L + 1, ChronoUnit.DAYS));
    UUID secondIdle = member();
    give(secondIdle, 80);
    lastActivity(secondIdle, now().minus(EXPIRY_MONTHS * 31L + 1, ChronoUnit.DAYS));
    UUID firstTwin = member();
    birthday(firstTwin, MonthDay.from(DAY), now().minus(2, ChronoUnit.DAYS));
    UUID secondTwin = member();
    birthday(secondTwin, MonthDay.from(DAY), now().minus(2, ChronoUnit.DAYS));

    Summary summary = run(DAY);

    assertThat(summary.expired()).isEqualTo(2);
    assertThat(summary.birthdayBonuses()).isEqualTo(2);
    assertThat(rows(firstIdle, "EXPIRY")).containsExactly(-120);
    assertThat(rows(secondIdle, "EXPIRY")).containsExactly(-80);
    assertThat(rows(firstTwin, "BIRTHDAY_BONUS")).containsExactly(25);
    assertThat(rows(secondTwin, "BIRTHDAY_BONUS")).containsExactly(25);
    assertThat(campaignOf(secondTwin)).isEqualTo(campaign);
  }

  @Test
  void oneMemberFailing_leavesTheOthersChanged_andFailsTheRunSoItIsRetried() {
    UUID failing = member();
    give(failing, 100);
    lastActivity(failing, now().minus(EXPIRY_MONTHS * 31L + 1, ChronoUnit.DAYS));
    UUID other = member();
    give(other, 60);
    lastActivity(other, now().minus(EXPIRY_MONTHS * 31L + 1, ChronoUnit.DAYS));
    doThrow(new IllegalStateException("lock lost"))
        .when(nightlyMembers)
        .lockExpiring(eq(failing), any(), anyInt());

    assertThatThrownBy(() -> run(today))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("1 loyalty members could not be changed; the run will be retried");

    assertThat(balance(failing)).isEqualTo(100);
    assertThat(rows(failing, "EXPIRY")).isEmpty();
    assertThat(balance(other)).isZero();
    assertThat(rows(other, "EXPIRY")).containsExactly(-60);
  }

  @Test
  void endedOverride_isCleared_andTheChangeBackIsRecorded() {
    UUID gold =
        as(() ->
            tiers
                .create(
                    new LoyaltyTiers.TierDraft("Gold", 500, BigDecimal.ONE, TestData.title(), true))
                .id());
    UUID member = member();
    jdbc.sql(
            """
            update loyalty_members
               set tier_override_id = :gold, tier_override_until = :until
             where id = :member
            """)
        .param("gold", gold)
        .param("until", utc(now().minus(1, ChronoUnit.HOURS)))
        .param("member", member)
        .update();

    Summary summary = run(today);

    assertThat(summary.overridesEnded()).isEqualTo(1);
    assertThat(
            jdbc.sql("select tier_override_id from loyalty_members where id = :member")
                .param("member", member)
                .query(UUID.class)
                .optional())
        .isEmpty();
    assertThat(
            jdbc.sql(
                    """
                    select reason || ' ' || note from loyalty_tier_changes
                     where member_id = :member and from_tier_id = :gold and to_tier_id is null
                    """)
                .param("member", member)
                .param("gold", gold)
                .query(String.class)
                .list())
        .containsExactly("OVERRIDE_CLEARED %s".formatted(LoyaltyNightly.OVERRIDE_ENDED));
    assertThat(run(today).overridesEnded()).isZero();
  }

  @Test
  void birthday_paysEachCampaignOncePerYear_onlyToMembersInTheProgramWithSettledBirthdays() {
    final UUID campaign = birthdayCampaign(50, null);
    UUID celebrating = member();
    birthday(celebrating, MonthDay.from(DAY), now().minus(2, ChronoUnit.DAYS));
    UUID justSet = member();
    birthday(justSet, MonthDay.from(DAY), now());
    UUID left = member();
    birthday(left, MonthDay.from(DAY), now().minus(2, ChronoUnit.DAYS));
    jdbc.sql("update loyalty_members set left_at = now() where id = :member")
        .param("member", left)
        .update();
    UUID otherDay = member();
    birthday(otherDay, MonthDay.from(DAY.plusDays(1)), now().minus(2, ChronoUnit.DAYS));

    Summary first = run(DAY);
    Summary again = run(DAY);

    assertThat(first.birthdayBonuses()).isEqualTo(1);
    assertThat(again.birthdayBonuses()).isZero();
    assertThat(rows(celebrating, "BIRTHDAY_BONUS")).containsExactly(50);
    assertThat(campaignOf(celebrating)).isEqualTo(campaign);
    assertThat(rows(justSet, "BIRTHDAY_BONUS")).isEmpty();
    assertThat(rows(left, "BIRTHDAY_BONUS")).isEmpty();
    assertThat(rows(otherDay, "BIRTHDAY_BONUS")).isEmpty();
    // Moving the birthday to another day in the same year pays nothing more; the next day pays
    // only the member whose birthday it is.
    birthday(celebrating, MonthDay.from(DAY.plusDays(1)), now().minus(2, ChronoUnit.DAYS));
    assertThat(run(DAY.plusDays(1)).birthdayBonuses()).isEqualTo(1);
    assertThat(rows(celebrating, "BIRTHDAY_BONUS")).containsExactly(50);
    assertThat(rows(otherDay, "BIRTHDAY_BONUS")).containsExactly(50);
  }

  @Test
  void birthday_onFebruary29_isPaidOnFebruary28InOtherYears_andTheCampaignTierIsMet() {
    UUID gold =
        as(() ->
            tiers
                .create(
                    new LoyaltyTiers.TierDraft("Gold", 500, BigDecimal.ONE, TestData.title(), true))
                .id());
    birthdayCampaign(40, null);
    birthdayCampaign(500, gold);
    UUID leapling = member();
    birthday(leapling, MonthDay.of(2, 29), now().minus(2, ChronoUnit.DAYS));

    assertThat(run(LocalDate.of(2027, 2, 27)).birthdayBonuses()).isZero();
    assertThat(run(LocalDate.of(2027, 2, 28)).birthdayBonuses()).isEqualTo(1);
    // The leap day itself pays in a leap year, once for that year.
    assertThat(run(LocalDate.of(2028, 2, 28)).birthdayBonuses()).isZero();
    assertThat(run(LocalDate.of(2028, 2, 29)).birthdayBonuses()).isEqualTo(1);
    assertThat(rows(leapling, "BIRTHDAY_BONUS")).containsExactly(40, 40);
  }

  @Test
  void managerAdjustmentWaitingMoreThanSevenDays_expires_evenWithTheProgramOff() {
    program(false);
    UUID member = member();
    UUID manager = user();
    UUID stale = pendingAdjustment(member, manager, now().minus(8, ChronoUnit.DAYS));
    UUID fresh = pendingAdjustment(member, manager, now().minus(6, ChronoUnit.DAYS));

    Summary summary = run(today);

    assertThat(summary.adjustmentsExpired()).isEqualTo(1);
    assertThat(adjustmentStatus(stale)).isEqualTo("EXPIRED");
    assertThat(adjustmentStatus(fresh)).isEqualTo("PENDING");
    assertThat(run(today).adjustmentsExpired()).isZero();
  }

  @Test
  void programOff_runsOnlyTheBalanceCheck_whichReportsBalancesTheLedgerDoesNotExplain() {
    program(false);
    UUID idle = member();
    give(idle, 300);
    lastActivity(idle, now().minus(EXPIRY_MONTHS * 31L + 1, ChronoUnit.DAYS));
    jdbc.sql("update loyalty_members set balance = balance + 5 where id = :member")
        .param("member", idle)
        .update();

    Summary summary = run(today);

    assertThat(summary.expired()).isZero();
    assertThat(summary.balanceMismatches()).isEqualTo(1);
    assertThat(balance(idle)).isEqualTo(305);
  }

  private void program(boolean enabled) {
    long version =
        jdbc.sql(
                """
                select coalesce(max(version) + 1, 0) from loyalty_settings where tenant_id = :tenant
                """)
            .param("tenant", tenant.getId())
            .query(Long.class)
            .single();
    as(() ->
        settings.replace(
            IfMatch.require("\"%d\"".formatted(version)), enabled, 0, TERMS, Set.of()));
  }

  private Summary run(LocalDate day) {
    return as(() -> nightly.run(day));
  }

  private UUID birthdayCampaign(int bonus, UUID minTier) {
    return as(() ->
        campaigns
            .create(
                new LoyaltyCampaign.Details(
                    TestData.title(),
                    null,
                    Campaign.Type.BIRTHDAY,
                    null,
                    bonus,
                    Set.of(),
                    Set.of(),
                    Set.of(),
                    null,
                    null,
                    minTier,
                    true),
                user())
            .id());
  }

  /** A customer who joined the program, by member id. */
  private UUID member() {
    UUID user = user();
    return as(() -> ledger.memberFor(user).getId());
  }

  private void give(UUID member, int points) {
    as(() ->
        ledger.post(
            LedgerPosting.of(
                member,
                LedgerEntry.Type.EARN,
                points,
                LedgerEntry.Source.ORDER,
                UUID.randomUUID())));
  }

  private void lastActivity(UUID member, Instant at) {
    jdbc.sql(
            """
            update loyalty_members set last_activity_at = :at, created_at = :at where id = :member
            """)
        .param("at", utc(at))
        .param("member", member)
        .update();
  }

  private void birthday(UUID member, MonthDay day, Instant setAt) {
    jdbc.sql(
            """
            update loyalty_members
               set birth_month = :month, birth_day = :day, birthday_set_at = :setAt
             where id = :member
            """)
        .param("month", day.getMonthValue())
        .param("day", day.getDayOfMonth())
        .param("setAt", utc(setAt))
        .param("member", member)
        .update();
  }

  private UUID pendingAdjustment(UUID member, UUID manager, Instant createdAt) {
    UUID id = UUID.randomUUID();
    jdbc.sql(
            """
            insert into loyalty_pending_adjustments
                (id, tenant_id, member_id, points, reason, requested_by, why, created_at)
            values (:id, :tenantId, :member, 600, 'Sorry', :manager, 'OVER_ONE_ADJUSTMENT', :at)
            """)
        .param("id", id)
        .param("tenantId", tenant.getId())
        .param("member", member)
        .param("manager", manager)
        .param("at", utc(createdAt))
        .update();
    return id;
  }

  private String adjustmentStatus(UUID id) {
    return jdbc.sql(
            "select status from loyalty_pending_adjustments where tenant_id = :tenantId and id ="
                + " :id")
        .param("tenantId", tenant.getId())
        .param("id", id)
        .query(String.class)
        .single();
  }

  private int balance(UUID member) {
    return jdbc.sql("select balance from loyalty_members where id = :member")
        .param("member", member)
        .query(Integer.class)
        .single();
  }

  private List<Integer> rows(UUID member, String type) {
    return jdbc.sql(
            """
            select points from loyalty_ledger_entries
             where member_id = :member and entry_type = :type
             order by created_at, id
            """)
        .param("member", member)
        .param("type", type)
        .query(Integer.class)
        .list();
  }

  private String reason(UUID member, String type) {
    return jdbc.sql(
            """
            select reason from loyalty_ledger_entries where member_id = :member and entry_type = :type
            """)
        .param("member", member)
        .param("type", type)
        .query(String.class)
        .single();
  }

  private UUID campaignOf(UUID member) {
    return jdbc.sql(
            """
            select campaign_id from loyalty_ledger_entries
             where member_id = :member and entry_type = 'BIRTHDAY_BONUS'
            """)
        .param("member", member)
        .query(UUID.class)
        .single();
  }

  private UUID user() {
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
    return user;
  }

  private static Instant now() {
    return Instant.now();
  }

  private static OffsetDateTime utc(Instant time) {
    return OffsetDateTime.ofInstant(time, ZoneOffset.UTC);
  }

  private <T> T as(Supplier<T> work) {
    return TwoTenants.as(tenant, work);
  }
}
