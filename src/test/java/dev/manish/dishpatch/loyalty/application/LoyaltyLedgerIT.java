package dev.manish.dishpatch.loyalty.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry.Source;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry.Type;
import dev.manish.dishpatch.loyalty.domain.LedgerPosting;
import dev.manish.dishpatch.loyalty.domain.LoyaltyMember;
import dev.manish.dishpatch.loyalty.domain.LoyaltySettings;
import dev.manish.dishpatch.loyalty.domain.LoyaltyTier;
import dev.manish.dishpatch.loyalty.domain.ProgramTerms;
import dev.manish.dishpatch.loyalty.domain.Tier;
import dev.manish.dishpatch.loyalty.infrastructure.LedgerEntryRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyMemberRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltySettingsRepository;
import dev.manish.dishpatch.loyalty.infrastructure.LoyaltyTierRepository;
import dev.manish.dishpatch.loyalty.infrastructure.MemberBalances;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The points ledger against the real schema: postings move the cached balance and add one row in
 * the same transaction, a repeated key posts once, a balance never goes below zero even under
 * concurrent redemptions, rows can never be changed, the balance check finds a tampered balance,
 * and tenants never see each other's members or rows.
 *
 * <p>Ledger rows cannot be deleted, so each test leaves its own two tenants behind, named uniquely.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class LoyaltyLedgerIT {

  @Autowired private LoyaltyLedger ledger;
  @Autowired private LoyaltyMemberRepository members;
  @Autowired private LedgerEntryRepository entries;
  @Autowired private LoyaltySettingsRepository settings;
  @Autowired private LoyaltyTierRepository tiers;
  @Autowired private MemberBalances balances;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private DataSource dataSource;

  private JdbcClient jdbc;
  private TwoTenants tenants;
  private UUID userId;
  private UUID memberId;

  @BeforeEach
  void createMember() {
    jdbc = JdbcClient.create(dataSource);
    tenants =
        TwoTenants.create(
            tenantRepository, "lty-%s".formatted(UUID.randomUUID().toString().substring(0, 8)));
    userId = user(tenants.owner());
    memberId = inOwner(() -> ledger.memberFor(userId).getId());
  }

  @Test
  void memberFor_makesTheUserMemberOnlyOnce() {
    LoyaltyMember member = inOwner(() -> ledger.memberFor(userId));

    assertThat(member.getId()).isEqualTo(memberId);
    assertThat(member.getUserId()).isEqualTo(userId);
    assertThat(member.getBalance()).isZero();
    assertThat(member.getLifetimePoints()).isZero();
    assertThat(member.getLastActivityAt()).isEmpty();
    assertThat(member.getTierId()).isEmpty();
    assertThat(member.getTierOverrideId()).isEmpty();
    assertThat(member.getTierOverrideUntil()).isEmpty();
    assertThat(member.hasLeft()).isFalse();
    assertThat(inOwner(() -> members.findByUserId(userId)).map(LoyaltyMember::getId))
        .contains(memberId);
  }

  @Test
  void memberFor_refusesUsersOfAnotherTenantOrNone() {
    UUID stranger = user(tenants.other());

    assertRefused(
        () -> inOwner(() -> ledger.memberFor(stranger)), LoyaltyErrorCode.LOYALTY_MEMBER_NOT_FOUND);
    assertRefused(
        () -> inOwner(() -> ledger.memberFor(UUID.randomUUID())),
        LoyaltyErrorCode.LOYALTY_MEMBER_NOT_FOUND);
  }

  @Test
  void post_movesTheBalanceAndAddsTheRowWithTheBalanceItLeft() {
    UUID order = UUID.randomUUID();
    LedgerEntry earned = post(LedgerPosting.of(memberId, Type.EARN, 120, Source.ORDER, order));
    LedgerEntry spent =
        post(
            LedgerPosting.of(memberId, Type.REDEEM, -100, Source.ORDER, order)
                .withReason("Paid with points", null));

    assertThat(earned.getBalanceAfter()).isEqualTo(120);
    assertThat(spent.getBalanceAfter()).isEqualTo(20);
    LedgerEntry saved = inOwner(() -> entries.findById(spent.getId()).orElseThrow());
    assertThat(saved.getPoints()).isEqualTo(-100);
    assertThat(saved.getType()).isEqualTo(Type.REDEEM);
    assertThat(saved.getReason()).contains("Paid with points");
    assertThat(saved.getCreatedAt()).isNotNull();
    LoyaltyMember member = member();
    assertThat(member.getBalance()).isEqualTo(20);
    // Redemptions are activity but do not move lifetime points.
    assertThat(member.getLifetimePoints()).isEqualTo(120);
    assertThat(member.getLastActivityAt()).isPresent();
  }

  @Test
  void post_movesLifetimePointsDownToZeroAtMost_andOnlyActivityStartsTheExpiryClock() {
    UUID order = UUID.randomUUID();
    post(LedgerPosting.of(memberId, Type.REDEEM_REVERSAL, 30, Source.ORDER, order));
    assertThat(member().getLastActivityAt()).isEmpty();
    assertThat(member().getLifetimePoints()).isZero();

    post(LedgerPosting.of(memberId, Type.EARN_REVERSAL, -10, Source.ORDER, order));

    assertThat(member().getBalance()).isEqualTo(20);
    assertThat(member().getLifetimePoints()).isZero();
    assertThat(member().getLastActivityAt()).isEmpty();
  }

  @Test
  void post_answersRepeatedKeysWithTheFirstRow_andTellsKeysApart() {
    UUID order = UUID.randomUUID();
    UUID campaign = UUID.randomUUID();
    LedgerPosting bonus =
        LedgerPosting.of(memberId, Type.CAMPAIGN_BONUS, 40, Source.ORDER, order)
            .withKey(campaign.toString());

    LedgerEntry first = post(bonus);
    LedgerEntry again = post(bonus.withReason("Retried", null));
    LedgerEntry other = post(bonus.withKey("another campaign"));

    assertThat(again.getId()).isEqualTo(first.getId());
    assertThat(again.getReason()).isEmpty();
    assertThat(other.getId()).isNotEqualTo(first.getId());
    assertThat(member().getBalance()).isEqualTo(80);
    assertThat(rowCount(tenants.owner())).isEqualTo(2);
  }

  @Test
  void post_refusesToTakeTheBalanceBelowZero_andChangesNothing() {
    post(LedgerPosting.of(memberId, Type.EARN, 50, Source.ORDER, UUID.randomUUID()));

    assertRefused(
        () -> post(LedgerPosting.of(memberId, Type.REDEEM, -60, Source.ORDER, UUID.randomUUID())),
        LoyaltyErrorCode.LOYALTY_INSUFFICIENT_POINTS);

    assertThat(member().getBalance()).isEqualTo(50);
    assertThat(rowCount(tenants.owner())).isEqualTo(1);
  }

  @Test
  void anyMixOfPostings_keepsTheBalanceEqualToTheLedgerAndNeverBelowZero() {
    SecureRandom random = new SecureRandom();
    int expected = 0;
    for (int i = 0; i < 200; i++) {
      int points = 1 + random.nextInt(150);
      LedgerPosting posting =
          switch (random.nextInt(3)) {
            case 0 ->
                LedgerPosting.of(memberId, Type.EARN, points, Source.ORDER, UUID.randomUUID());
            case 1 ->
                LedgerPosting.of(memberId, Type.REDEEM, -points, Source.ORDER, UUID.randomUUID());
            default ->
                LedgerPosting.of(
                        memberId,
                        Type.ADJUSTMENT,
                        random.nextBoolean() ? points : -points,
                        Source.ADJUSTMENT,
                        UUID.randomUUID())
                    .withReason("Goodwill", null);
          };
      try {
        LedgerEntry row = post(posting);
        expected += posting.points();
        assertThat(row.getBalanceAfter()).isEqualTo(expected);
      } catch (DomainException refused) {
        assertThat(refused.code()).isEqualTo(LoyaltyErrorCode.LOYALTY_INSUFFICIENT_POINTS);
        assertThat(expected + posting.points()).isNegative();
      }
      assertThat(expected).isNotNegative();
    }

    assertThat(member().getBalance()).isEqualTo(expected);
    assertThat(
            jdbc.sql(
                    """
                    select coalesce(sum(points), 0) from loyalty_ledger_entries
                     where tenant_id = :tenant and member_id = :member
                    """)
                .param("tenant", tenants.owner().getId())
                .param("member", memberId)
                .query(Integer.class)
                .single())
        .isEqualTo(expected);
    assertThat(inOwner(() -> ledger.balanceMismatches(10))).isEmpty();
  }

  @Test
  void post_neverOverspends_whenTwoRedemptionsRaceForOneBalance() throws Exception {
    post(LedgerPosting.of(memberId, Type.EARN, 100, Source.ORDER, UUID.randomUUID()));

    List<Object> outcomes =
        race(() ->
            post(LedgerPosting.of(memberId, Type.REDEEM, -60, Source.ORDER, UUID.randomUUID())));

    assertThat(outcomes).filteredOn(LedgerEntry.class::isInstance).hasSize(1);
    assertThat(outcomes)
        .filteredOn(DomainException.class::isInstance)
        .singleElement()
        .extracting(outcome -> ((DomainException) outcome).code())
        .isEqualTo(LoyaltyErrorCode.LOYALTY_INSUFFICIENT_POINTS);
    assertThat(member().getBalance()).isEqualTo(40);
    assertThat(inOwner(() -> ledger.balanceMismatches(10))).isEmpty();
  }

  @Test
  void post_postsOnce_whenTheSameKeyRacesItself() throws Exception {
    LedgerPosting earn = LedgerPosting.of(memberId, Type.EARN, 75, Source.ORDER, UUID.randomUUID());

    List<Object> outcomes = race(() -> post(earn));

    assertThat(outcomes)
        .extracting(outcome -> ((LedgerEntry) outcome).getId())
        .containsOnly(((LedgerEntry) outcomes.getFirst()).getId());
    assertThat(member().getBalance()).isEqualTo(75);
    assertThat(rowCount(tenants.owner())).isEqualTo(1);
  }

  @Test
  void ledgerRows_canNeverBeChangedOrRemoved() {
    LedgerEntry entry =
        post(LedgerPosting.of(memberId, Type.EARN, 10, Source.ORDER, UUID.randomUUID()));

    assertThatThrownBy(() ->
            jdbc.sql("update loyalty_ledger_entries set points = 1000 where id = :id")
                .param("id", entry.getId())
                .update())
        .isInstanceOf(DataAccessException.class)
        .rootCause()
        .hasMessageContaining("append-only");
    assertThatThrownBy(() ->
            jdbc.sql("delete from loyalty_ledger_entries where id = :id")
                .param("id", entry.getId())
                .update())
        .isInstanceOf(DataAccessException.class)
        .rootCause()
        .hasMessageContaining("permission denied for table loyalty_ledger_entries");
    assertThat(inOwner(() -> entries.findById(entry.getId())).map(LedgerEntry::getPoints))
        .contains(10);
  }

  @Test
  void balanceMismatches_findsBalancesThatNoLongerMatchTheLedger() {
    post(LedgerPosting.of(memberId, Type.EARN, 30, Source.ORDER, UUID.randomUUID()));
    UUID idle = inOwner(() -> ledger.memberFor(user(tenants.owner())).getId());
    assertThat(inOwner(() -> ledger.balanceMismatches(10))).isEmpty();

    jdbc.sql("update loyalty_members set balance = 500 where id = :id")
        .param("id", memberId)
        .update();

    assertThat(inOwner(() -> ledger.balanceMismatches(10)))
        .containsExactly(new MemberBalances.Mismatch(memberId, 500, 30));
    assertThat(idle).isNotEqualTo(memberId);
  }

  @Test
  void tenants_neverSeeOrChangeEachOthersMembersAndRows() {
    LedgerEntry entry =
        post(LedgerPosting.of(memberId, Type.EARN, 25, Source.ORDER, UUID.randomUUID()));
    UUID theirMember =
        TwoTenants.as(tenants.other(), () -> ledger.memberFor(user(tenants.other())).getId());
    jdbc.sql("update loyalty_members set balance = 999 where id = :id")
        .param("id", theirMember)
        .update();

    TwoTenants.as(
        tenants.other(),
        () -> {
          assertThat(members.findById(memberId)).isEmpty();
          assertThat(entries.findById(entry.getId())).isEmpty();
          assertThat(entries.findByKey(entry.key())).isEmpty();
          assertThat(ledger.balanceMismatches(10))
              .extracting(MemberBalances.Mismatch::memberId)
              .containsExactly(theirMember);
          return null;
        });
    assertRefused(
        () ->
            TwoTenants.as(
                tenants.other(),
                () ->
                    ledger.post(
                        LedgerPosting.of(memberId, Type.EARN, 5, Source.ORDER, UUID.randomUUID()))),
        LoyaltyErrorCode.LOYALTY_MEMBER_NOT_FOUND);
    assertThat(inOwner(() -> ledger.balanceMismatches(10))).isEmpty();
    assertThat(member().getBalance()).isEqualTo(25);
  }

  @Test
  void settings_startWithTheDefaults_andThereIsOneRowPerTenant() {
    inOwner(() -> settings.saveAndFlush(LoyaltySettings.defaults()));

    LoyaltySettings saved = inOwner(() -> settings.findCurrent().orElseThrow());

    assertThat(saved.isEnabled()).isFalse();
    assertThat(saved.getSignupBonus()).isZero();
    assertThat(saved.terms()).isEqualTo(ProgramTerms.DEFAULTS);
    assertThat(TwoTenants.as(tenants.other(), () -> settings.findCurrent())).isEmpty();
    assertThatThrownBy(() -> inOwner(() -> settings.saveAndFlush(LoyaltySettings.defaults())))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void tiers_areReadBack_andNamesAndThresholdsAreUnique() {
    UUID goldId =
        inOwner(() ->
            tiers
                .saveAndFlush(
                    LoyaltyTier.create(" Gold ", 500, new BigDecimal("1.50"), "Free drink"))
                .getId());

    LoyaltyTier gold = inOwner(() -> tiers.findById(goldId).orElseThrow());

    assertThat(gold.toTier())
        .isEqualTo(new Tier(goldId, "Gold", 500, new BigDecimal("1.50"), true));
    assertThat(gold.getBenefits()).contains("Free drink");
    assertThatThrownBy(() ->
            inOwner(
                () -> tiers.saveAndFlush(LoyaltyTier.create("GOLD", 900, BigDecimal.ONE, null))))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(() ->
            inOwner(
                () -> tiers.saveAndFlush(LoyaltyTier.create("Silver", 500, BigDecimal.ONE, null))))
        .isInstanceOf(DataIntegrityViolationException.class);
    // Another tenant may use the same name and threshold.
    assertThat(
            TwoTenants.as(
                tenants.other(),
                () -> tiers.saveAndFlush(LoyaltyTier.create("Gold", 500, BigDecimal.ONE, null))))
        .isNotNull();
  }

  @Test
  void schema_refusesPointsWithTheWrongSignForTheirType() {
    assertThatThrownBy(() ->
            jdbc.sql(
                    """
                    insert into loyalty_ledger_entries
                        (id, tenant_id, member_id, entry_type, points, balance_after, source_type,
                         source_id)
                    values (:id, :tenant, :member, 'EARN', -5, 0, 'ORDER', :source)
                    """)
                .param("id", UUID.randomUUID())
                .param("tenant", tenants.owner().getId())
                .param("member", memberId)
                .param("source", UUID.randomUUID())
                .update())
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  /** Runs the same work on two threads at once, and returns each result or exception. */
  private List<Object> race(Callable<Object> work) throws InterruptedException, ExecutionException {
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      List<Future<Object>> futures = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        futures.add(
            pool.submit(() -> {
              start.await();
              try {
                return work.call();
              } catch (DomainException e) {
                return e;
              }
            }));
      }
      start.countDown();
      List<Object> outcomes = new ArrayList<>();
      for (Future<Object> future : futures) {
        outcomes.add(future.get(30, TimeUnit.SECONDS));
      }
      return outcomes;
    } catch (TimeoutException e) {
      throw new IllegalStateException("The racing postings did not finish", e);
    } finally {
      pool.shutdownNow();
    }
  }

  private LedgerEntry post(LedgerPosting posting) {
    return inOwner(() -> ledger.post(posting));
  }

  private LoyaltyMember member() {
    return inOwner(() -> members.findById(memberId).orElseThrow());
  }

  private long rowCount(Tenant tenant) {
    return jdbc.sql("select count(*) from loyalty_ledger_entries where tenant_id = :tenant")
        .param("tenant", tenant.getId())
        .query(Long.class)
        .single();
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

  private <T> T inOwner(Supplier<T> work) {
    return TwoTenants.as(tenants.owner(), work);
  }

  private static void assertRefused(Runnable call, LoyaltyErrorCode code) {
    assertThatThrownBy(call::run)
        .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo(code));
  }
}
