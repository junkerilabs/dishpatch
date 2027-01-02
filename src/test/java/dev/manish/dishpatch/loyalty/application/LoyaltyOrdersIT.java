package dev.manish.dishpatch.loyalty.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.loyalty.LoyaltyErrorCode;
import dev.manish.dishpatch.loyalty.LoyaltyOrders;
import dev.manish.dishpatch.loyalty.LoyaltyOrders.Earned;
import dev.manish.dishpatch.loyalty.LoyaltyOrders.OrderLoyalty;
import dev.manish.dishpatch.loyalty.LoyaltyOrders.Placed;
import dev.manish.dishpatch.loyalty.LoyaltyOrders.Reversed;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes.PricedLine;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes.Quote;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes.QuoteRequest;
import dev.manish.dishpatch.loyalty.domain.Campaign;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry;
import dev.manish.dishpatch.loyalty.domain.LedgerPosting;
import dev.manish.dishpatch.loyalty.domain.LoyaltyCampaign;
import dev.manish.dishpatch.loyalty.domain.LoyaltyReward;
import dev.manish.dishpatch.loyalty.domain.ProgramTerms;
import dev.manish.dishpatch.loyalty.domain.Reward;
import dev.manish.dishpatch.platform.domain.Tenant;
import dev.manish.dishpatch.platform.infrastructure.TenantRepository;
import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.shared.error.DomainException;
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Points on orders against the real schema (KAN-123, KAN-124, BR-015): placement spends exactly
 * what the quote showed and records the promise, earning posts it once with the signup bonus and a
 * tier refresh, any refund takes back everything earned, spent points come back only on a cancel or
 * full refund, take-backs the balance cannot cover become points owed that later earnings pay back,
 * and races on one balance, one first order or one reward's last redemption never overspend.
 *
 * <p>The program: 1 point per dollar, blocks of 100 points worth 5.00 up to half the order, a 25
 * point signup bonus, and a Gold tier at 500 qualifying points. Ledger rows cannot be deleted, so
 * each test leaves its own tenants behind, named uniquely.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class LoyaltyOrdersIT {

  private static final ZoneId ZONE = ZoneId.of("America/Chicago");
  private static final int SIGNUP_BONUS = 25;
  private static final ProgramTerms TERMS =
      new ProgramTerms(
          BigDecimal.ONE, true, 100, new BigDecimal("5.00"), 100, 50, true, 12, false, 12);

  @Autowired private LoyaltyOrders loyaltyOrders;
  @Autowired private LoyaltyQuotes quotes;
  @Autowired private LoyaltyProgramSettings settings;
  @Autowired private LoyaltyTiers tiers;
  @Autowired private LoyaltyRewards rewards;
  @Autowired private LoyaltyCampaigns campaigns;
  @Autowired private LoyaltyMembership membership;
  @Autowired private LoyaltyLedger ledger;
  @Autowired private TransactionTemplate transactions;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private DataSource dataSource;

  private JdbcClient jdbc;
  private Tenant tenant;
  private UUID location;
  private UUID gold;

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
    tenant = TwoTenants.create(tenantRepository, "lyo-%s".formatted(TestData.hex(8))).owner();
    location = TestLocations.insert(jdbc, tenant.getId());
    as(() -> settings.replace(IfMatch.require("\"0\""), true, SIGNUP_BONUS, TERMS, Set.of()));
    gold =
        as(() ->
            tiers
                .create(
                    new LoyaltyTiers.TierDraft("Gold", 500, BigDecimal.ONE, TestData.title(), true))
                .id());
  }

  @Test
  void earn_postsThePromiseAndSignupBonusOnce_andPromotesTheTier() {
    UUID member = user();
    give(member, 450);

    Order first = place(member, "100.00", null, 0);
    assertThat(first.placed().earn().total()).isEqualTo(100);
    assertThat(balance(member)).isEqualTo(450);

    Earned earned = as(() -> loyaltyOrders.earn(first.id()));
    assertThat(earned).isEqualTo(new Earned(100 + SIGNUP_BONUS, 0));
    assertThat(balance(member)).isEqualTo(575);
    assertThat(rows(first.id())).containsOnlyKeys("EARN", "SIGNUP_BONUS");
    // 450 + 100 qualifying points reach Gold; the signup bonus does not count.
    assertThat(storedTier(member)).isEqualTo(gold);
    assertThat(tierChanges(member)).containsExactly("QUALIFIED");

    assertThat(as(() -> loyaltyOrders.earn(first.id()))).isEqualTo(Earned.NONE);
    assertThat(balance(member)).isEqualTo(575);

    Order second = place(member, "40.00", null, 0);
    assertThat(as(() -> loyaltyOrders.earn(second.id()))).isEqualTo(new Earned(40, 0));
    assertThat(rows(second.id())).containsOnlyKeys("EARN");
    assertThat(as(() -> ledger.balanceMismatches(10))).isEmpty();
  }

  @Test
  void earn_postsOnce_whenTheSameOrderEarnsTwiceAtOnce() throws Exception {
    UUID member = user();
    Order order = place(member, "60.00", null, 0);

    List<Object> outcomes =
        race(
            () -> as(() -> loyaltyOrders.earn(order.id())),
            () -> as(() -> loyaltyOrders.earn(order.id())));

    assertThat(outcomes).containsExactlyInAnyOrder(new Earned(60 + SIGNUP_BONUS, 0), Earned.NONE);
    assertThat(balance(member)).isEqualTo(60 + SIGNUP_BONUS);
  }

  @Test
  void placement_spendsExactlyWhatTheQuoteShowed() {
    UUID member = user();
    give(member, 600);
    UUID fiveOff = reward(null);
    OrderLoyalty request = request(UUID.randomUUID(), member, "100.00", fiveOff, 0);
    Quote quote =
        as(() ->
            quotes.quote(
                new QuoteRequest(
                    member,
                    location,
                    ZONE,
                    request.lines(),
                    request.subtotalAfterCoupon(),
                    fiveOff,
                    0)));

    Order order = place(member, "100.00", fiveOff, 0);

    assertThat(order.placed().discount()).isEqualTo(quote.selection().discount());
    assertThat(order.placed().discount()).isEqualTo(usd("5.00"));
    assertThat(order.placed().earn()).isEqualTo(quote.earn());
    assertThat(order.placed().pointsSpent()).isEqualTo(100);
    assertThat(order.placed().rewardId()).isEqualTo(fiveOff);
    assertThat(balance(member)).isEqualTo(500);
  }

  @Test
  void placement_refusesChoicesThatQuotesOnlyReport() {
    UUID member = user();
    give(member, 150);

    assertRefused(() -> place(member, "100.00", null, 200), "LOYALTY_INSUFFICIENT_POINTS");
    assertRefused(() -> place(member, "100.00", null, 150), "LOYALTY_POINTS_NOT_IN_BLOCKS");
    assertRefused(() -> place(member, "100.00", reward(null), 100), "LOYALTY_REWARD_AND_POINTS");
    assertRefused(
        () -> place(member, "100.00", UUID.randomUUID(), 0), "LOYALTY_REWARD_UNAVAILABLE");
    assertThat(balance(member)).isEqualTo(150);
    assertThat(loyaltyOrderCount()).isZero();
  }

  /** A quote counts first orders as placing one does, so it promises what the order earns. */
  @Test
  void firstOrderBonus_isQuotedUntilTheMemberHasAnOrderThatCounts() {
    as(() -> campaign(Campaign.Type.FIRST_ORDER, 50));
    UUID member = user();
    assertThat(pointsQuoted(member)).isEqualTo(70);

    Order first = place(member, "20.00", null, 0);
    assertThat(first.placed().earn().total()).isEqualTo(70);
    assertThat(pointsQuoted(member)).isEqualTo(20);

    as(() -> loyaltyOrders.cancel(first.id()));
    assertThat(pointsQuoted(member)).isEqualTo(70);
    assertThat(place(member, "20.00", null, 0).placed().earn().total()).isEqualTo(70);
  }

  @Test
  void firstOrderBonus_staysWithTheFirstOrder_whenItIsPricedAgain() {
    as(() -> campaign(Campaign.Type.FIRST_ORDER, 30));
    UUID member = user();
    give(member, 100);
    Order order = place(member, "100.00", null, 100);

    // 100.00 less 5.00 for the points, and then 20.00 that staff took off.
    as(() ->
        transactions.execute(status -> {
          loyaltyOrders.repriceEarning(request(order.id(), member, "80.00", null, 0));
          return null;
        }));

    assertThat(as(() -> loyaltyOrders.earn(order.id())))
        .isEqualTo(new Earned(75 + 30 + SIGNUP_BONUS, 0));
  }

  @Test
  void firstOrderBonus_goesToOneOrder_whenTwoFirstOrdersRace() throws Exception {
    as(() -> campaign(Campaign.Type.FIRST_ORDER, 50));
    UUID member = user();

    List<Object> outcomes =
        race(() -> place(member, "20.00", null, 0), () -> place(member, "30.00", null, 0));

    assertThat(outcomes)
        .extracting(outcome -> ((Order) outcome).placed().earn().rows().size())
        .containsExactlyInAnyOrder(1, 2);
    assertThat(
            jdbc.sql(
                    "select count(*) from loyalty_orders where tenant_id = :tenant and first_order")
                .param("tenant", tenant.getId())
                .query(Long.class)
                .single())
        .isEqualTo(1);
  }

  @Test
  void redemptions_neverOverspend_whenTwoRaceForOneBalance() throws Exception {
    UUID member = user();
    give(member, 600);

    List<Object> outcomes =
        race(() -> place(member, "100.00", null, 400), () -> place(member, "100.00", null, 400));

    assertThat(outcomes).filteredOn(Order.class::isInstance).hasSize(1);
    assertThat(outcomes)
        .filteredOn(DomainException.class::isInstance)
        .singleElement()
        .extracting(outcome -> ((DomainException) outcome).code())
        .isEqualTo(LoyaltyErrorCode.LOYALTY_INSUFFICIENT_POINTS);
    assertThat(balance(member)).isEqualTo(200);
    assertThat(as(() -> ledger.balanceMismatches(10))).isEmpty();
  }

  @Test
  void rewardCap_countsOnlyRedemptionsNotGivenBack_evenWhenTwoMembersRace() throws Exception {
    UUID lastOne = reward(1);
    UUID ana = user();
    UUID bo = user();
    give(ana, 600);
    give(bo, 600);

    List<Object> outcomes =
        race(() -> place(ana, "50.00", lastOne, 0), () -> place(bo, "50.00", lastOne, 0));

    assertThat(outcomes).filteredOn(Order.class::isInstance).hasSize(1);
    assertThat(outcomes)
        .filteredOn(DomainException.class::isInstance)
        .singleElement()
        .extracting(outcome -> ((DomainException) outcome).code())
        .isEqualTo(LoyaltyErrorCode.LOYALTY_REWARD_UNAVAILABLE);

    Order winner =
        outcomes.stream().filter(Order.class::isInstance).map(Order.class::cast).findFirst().get();
    as(() -> loyaltyOrders.cancel(winner.id()));
    UUID loser = winner.customer().equals(ana) ? bo : ana;
    assertThat(place(loser, "50.00", lastOne, 0).placed().pointsSpent()).isEqualTo(100);
  }

  @Test
  void cancel_givesBackWhatWasSpent_andTakesBackEverythingEarned() {
    UUID member = user();
    give(member, 600);
    Order order = place(member, "100.00", null, 200);
    assertThat(order.placed().discount()).isEqualTo(usd("10.00"));
    as(() -> loyaltyOrders.earn(order.id()));
    assertThat(balance(member)).isEqualTo(400 + 90 + SIGNUP_BONUS);

    Reversed reversed = as(() -> loyaltyOrders.cancel(order.id()));

    assertThat(reversed).isEqualTo(new Reversed(90 + SIGNUP_BONUS, 0, 200));
    assertThat(balance(member)).isEqualTo(600);
    assertThat(rows(order.id()))
        .containsEntry("REDEEM_REVERSAL", 200)
        .containsEntry("EARN_REVERSAL", -90)
        .containsEntry("SIGNUP_BONUS_REVERSAL", -SIGNUP_BONUS);
    assertThat(unpairedReversals(order.id())).isZero();
    assertThat(as(() -> loyaltyOrders.cancel(order.id()))).isEqualTo(Reversed.NONE);
    assertThat(as(() -> loyaltyOrders.earn(order.id()))).isEqualTo(Earned.NONE);

    // The signup bonus went back with its order and is paid once per member, so not again.
    Order next = place(member, "10.00", null, 0);
    assertThat(as(() -> loyaltyOrders.earn(next.id()))).isEqualTo(new Earned(10, 0));
  }

  @Test
  void partialRefunds_takeBackTheirShare_andLeaveSpentPointsSpent() {
    UUID member = user();
    give(member, 600);
    Order order = place(member, "100.00", null, 200);
    as(() -> loyaltyOrders.earn(order.id()));

    // A quarter of 90 points and of the 25 for signing up, each rounded down.
    UUID quarter = UUID.randomUUID();
    assertThat(refund(order, quarter, "0.25", false)).isEqualTo(new Reversed(22 + 6, 0, 0));
    assertThat(refund(order, quarter, "0.25", false)).isEqualTo(Reversed.NONE);
    assertThat(refund(order, UUID.randomUUID(), "0.25", false)).isEqualTo(Reversed.NONE);
    // Half in all: 45 and 12, less what went back before.
    assertThat(refund(order, UUID.randomUUID(), "0.5", false))
        .isEqualTo(new Reversed(23 + 6, 0, 0));
    assertThat(balance(member)).isEqualTo(400 + 90 + SIGNUP_BONUS - 57);

    UUID fullRefund = UUID.randomUUID();
    assertThat(refund(order, fullRefund, "1", true))
        .isEqualTo(new Reversed(90 + SIGNUP_BONUS - 57, 0, 200));
    assertThat(refund(order, UUID.randomUUID(), "1", true)).isEqualTo(Reversed.NONE);
    assertThat(balance(member)).isEqualTo(600);
    assertThat(
            jdbc.sql(
                    """
                    select source_type from loyalty_ledger_entries
                     where order_id = :order and entry_type = 'REDEEM_REVERSAL'
                       and source_id = :refund
                    """)
                .param("order", order.id())
                .param("refund", fullRefund)
                .query(String.class)
                .single())
        .isEqualTo("REFUND");
  }

  @Test
  void refundOfSpentPoints_leavesPointsOwed_whichTheNextEarningsPayBack() {
    UUID member = user();
    Order first = place(member, "100.00", null, 0);
    as(() -> loyaltyOrders.earn(first.id()));
    // The member spends 100 of their 125 points before the first order is refunded.
    Order second = place(member, "100.00", null, 100);
    assertThat(balance(member)).isEqualTo(25);

    Reversed refunded = refund(first, UUID.randomUUID(), "1", true);

    assertThat(refunded).isEqualTo(new Reversed(25, 100, 0));
    assertThat(balance(member)).isZero();
    assertThat(as(() -> membership.me(member).pointsOwed())).isEqualTo(100);

    // The second order paid 95 after its 5.00 off; all of it goes to the points owed.
    assertThat(as(() -> loyaltyOrders.earn(second.id()))).isEqualTo(new Earned(95, 95));
    assertThat(balance(member)).isZero();
    assertThat(rows(second.id())).containsEntry("EARN", 95).containsEntry("OWED_RECOVERY", -95);

    Order third = place(member, "10.00", null, 0);
    assertThat(as(() -> loyaltyOrders.earn(third.id()))).isEqualTo(new Earned(10, 5));
    assertThat(balance(member)).isEqualTo(5);
    assertThat(as(() -> membership.me(member).pointsOwed())).isZero();
    assertThat(as(() -> ledger.balanceMismatches(10))).isEmpty();
  }

  /** Points held by an unpaid order cannot shelter what an earlier refund took back (KAN-331). */
  @Test
  void pointsGivenBackByCancel_firstPayBackWhatTheMemberOwes_once() {
    UUID member = user();
    Order first = place(member, "100.00", null, 0);
    as(() -> loyaltyOrders.earn(first.id()));
    Order second = place(member, "100.00", null, 100);
    refund(first, UUID.randomUUID(), "1", true);
    assertThat(as(() -> membership.me(member).pointsOwed())).isEqualTo(100);

    assertThat(as(() -> loyaltyOrders.cancel(second.id()))).isEqualTo(new Reversed(0, 0, 100));

    assertThat(balance(member)).isZero();
    assertThat(as(() -> membership.me(member).pointsOwed())).isZero();
    as(() -> loyaltyOrders.cancel(second.id()));
    assertThat(balance(member)).isZero();
    assertThat(as(() -> ledger.balanceMismatches(10))).isEmpty();
  }

  @Test
  void owedSignupBonus_isPaidBackWithoutLoweringQualifyingPoints() {
    UUID member = user();
    Order first = place(member, "100.00", null, 0);
    as(() -> loyaltyOrders.earn(first.id()));
    final Order second = place(member, "100.00", null, 100);
    // Staff take 10 more, so the balance of 15 cannot cover the whole 25 point signup bonus.
    as(() ->
        ledger.post(
            LedgerPosting.of(
                ledger.memberFor(member).getId(),
                LedgerEntry.Type.ADJUSTMENT,
                -10,
                LedgerEntry.Source.ADJUSTMENT,
                UUID.randomUUID())));

    Reversed refunded = refund(first, UUID.randomUUID(), "1", true);

    // The bonus is taken back first, so what is owed is mostly earned points.
    assertThat(refunded).isEqualTo(new Reversed(15, 110, 0));
    assertThat(rows(first.id())).containsEntry("SIGNUP_BONUS_REVERSAL", -15);
    assertThat(rows(first.id())).doesNotContainKey("EARN_REVERSAL");
    assertThat(as(() -> loyaltyOrders.earn(second.id()))).isEqualTo(new Earned(95, 95));
    Order third = place(member, "20.00", null, 0);

    // The last 5 earned points owed are paid back first, then the 10 bonus points owed.
    assertThat(as(() -> loyaltyOrders.earn(third.id()))).isEqualTo(new Earned(20, 15));
    assertThat(rows(third.id()))
        .containsEntry("EARN", 20)
        .containsEntry("OWED_RECOVERY", -5)
        .containsEntry("SIGNUP_BONUS_REVERSAL", -10);
    assertThat(balance(member)).isEqualTo(5);
    assertThat(as(() -> membership.me(member).pointsOwed())).isZero();
    // Only the refunded order's 100 earned points leave the qualifying points, not its bonus.
    assertThat(qualifyingPoints(member)).isEqualTo(95 + 20);
    assertThat(as(() -> ledger.balanceMismatches(10))).isEmpty();
  }

  @Test
  void placement_repeated_returnsWhatTheFirstCallRecorded_andSpendsOnce() {
    UUID member = user();
    give(member, 300);
    UUID orderId = UUID.randomUUID();
    OrderLoyalty request = request(orderId, member, "100.00", null, 100);
    Placed first =
        as(() ->
            transactions.execute(status -> {
              insertOrder(orderId, member, "100.00");
              return loyaltyOrders.place(request);
            }));

    Placed again = as(() -> transactions.execute(status -> loyaltyOrders.place(request)));

    assertThat(again).isEqualTo(first);
    assertThat(balance(member)).isEqualTo(200);
    assertThat(rows(orderId)).containsOnly(Map.entry("REDEEM", -100));
    assertThat(loyaltyOrderCount()).isEqualTo(1);
  }

  @Test
  void refundBeforeEarning_leavesTheOrderTheRest() {
    UUID member = user();
    Order order = place(member, "100.00", null, 0);

    assertThat(refund(order, UUID.randomUUID(), "0.4", false)).isEqualTo(Reversed.NONE);
    assertThat(as(() -> loyaltyOrders.earn(order.id()))).isEqualTo(new Earned(60 + 15, 0));
    assertThat(balance(member)).isEqualTo(75);

    // A cancel takes what is left, once.
    assertThat(as(() -> loyaltyOrders.cancel(order.id()))).isEqualTo(new Reversed(75, 0, 0));
    assertThat(as(() -> loyaltyOrders.cancel(order.id()))).isEqualTo(Reversed.NONE);
    assertThat(balance(member)).isZero();
    assertThat(as(() -> ledger.balanceMismatches(10))).isEmpty();
  }

  @Test
  void fullRefundBeforeEarning_meansTheOrderNeverEarns() {
    UUID member = user();
    Order order = place(member, "100.00", null, 0);

    assertThat(refund(order, UUID.randomUUID(), "1", true)).isEqualTo(Reversed.NONE);
    assertThat(as(() -> loyaltyOrders.earn(order.id()))).isEqualTo(Earned.NONE);

    assertThat(balance(member)).isZero();
    assertThat(rows(order.id())).isEmpty();
  }

  @Test
  void shareThatTheMemberAlreadySpent_isOwed() {
    UUID member = user();
    Order first = place(member, "100.00", null, 0);
    as(() -> loyaltyOrders.earn(first.id()));
    place(member, "100.00", null, 100);
    assertThat(balance(member)).isEqualTo(25);

    assertThat(refund(first, UUID.randomUUID(), "0.5", false))
        .isEqualTo(new Reversed(25, 62 - 25, 0));
    assertThat(refund(first, UUID.randomUUID(), "1", true)).isEqualTo(new Reversed(0, 125 - 62, 0));
    assertThat(as(() -> membership.me(member).pointsOwed())).isEqualTo(100);
  }

  @Test
  void guestsAndMembersWhoLeft_neitherEarnNorSpend() {
    assertThat(place(null, "100.00", null, 0).placed()).isEqualTo(Placed.none(usd("100.00")));
    assertRefused(() -> place(null, "100.00", null, 100), "LOYALTY_SIGN_IN_REQUIRED");

    UUID member = user();
    give(member, 300);
    final Order before = place(member, "50.00", null, 0);
    as(() -> membership.leave(member));

    assertThat(place(member, "100.00", null, 0).placed().earn().total()).isZero();
    assertRefused(() -> place(member, "100.00", null, 100), "LOYALTY_MEMBERSHIP_LEFT");
    assertThat(as(() -> loyaltyOrders.earn(before.id()))).isEqualTo(Earned.NONE);
    assertThat(balance(member)).isEqualTo(300);
    assertThat(loyaltyOrderCount()).isEqualTo(1);

    UUID unknownOrder = UUID.randomUUID();
    assertThat(as(() -> loyaltyOrders.earn(unknownOrder))).isEqualTo(Earned.NONE);
    assertThat(as(() -> loyaltyOrders.cancel(unknownOrder))).isEqualTo(Reversed.NONE);
    assertThat(
            as(() -> loyaltyOrders.refund(unknownOrder, UUID.randomUUID(), BigDecimal.ONE, true)))
        .isEqualTo(Reversed.NONE);
  }

  @Test
  void signupBonus_isTheOneOfferedWhenTheOrderWasPlaced() {
    UUID early = user();
    UUID late = user();
    final Order before = place(early, "10.00", null, 0);
    as(() -> settings.replace(IfMatch.require("\"1\""), true, 0, TERMS, Set.of()));
    final Order after = place(late, "10.00", null, 0);
    as(() -> settings.replace(IfMatch.require("\"2\""), true, 500, TERMS, Set.of()));

    assertThat(as(() -> loyaltyOrders.earn(before.id())))
        .isEqualTo(new Earned(10 + SIGNUP_BONUS, 0));
    assertThat(as(() -> loyaltyOrders.earn(after.id()))).isEqualTo(new Earned(10, 0));
  }

  @Test
  void anOrderPaidInFullByCoupon_earnsNothing_andLeavesTheSignupBonusForTheNext() {
    as(() -> campaign(Campaign.Type.FIRST_ORDER, 50));
    UUID member = user();

    Order free = place(member, "0.00", null, 0);

    assertThat(free.placed().earn().total()).isZero();
    assertThat(as(() -> loyaltyOrders.earn(free.id()))).isEqualTo(Earned.NONE);
    assertThat(balance(member)).isZero();
    Order paid = place(member, "10.00", null, 0);
    assertThat(as(() -> loyaltyOrders.earn(paid.id()))).isEqualTo(new Earned(10 + SIGNUP_BONUS, 0));
  }

  @Test
  void programOff_earnsNothing_andRefusesRedemption() {
    as(() -> settings.replace(IfMatch.require("\"1\""), false, SIGNUP_BONUS, TERMS, Set.of()));
    UUID member = user();

    assertThat(place(member, "100.00", null, 0).placed()).isEqualTo(Placed.none(usd("100.00")));
    assertRefused(() -> place(member, "100.00", null, 100), "LOYALTY_PROGRAM_OFF");
    assertThat(loyaltyOrderCount()).isZero();
    assertThat(
            jdbc.sql("select count(*) from loyalty_members where user_id = :user")
                .param("user", member)
                .query(Long.class)
                .single())
        .isZero();
  }

  /** An order placed with loyalty, and who placed it. */
  private record Order(UUID id, UUID customer, Placed placed) {}

  private Reversed refund(Order order, UUID refund, String share, boolean giveBackSpent) {
    return as(() -> loyaltyOrders.refund(order.id(), refund, new BigDecimal(share), giveBackSpent));
  }

  /** Writes an order row and calls placement in one transaction, as checkout will. */
  private Order place(UUID customer, String subtotal, UUID reward, int points) {
    UUID orderId = UUID.randomUUID();
    Placed placed =
        as(() ->
            transactions.execute(status -> {
              insertOrder(orderId, customer, subtotal);
              return loyaltyOrders.place(request(orderId, customer, subtotal, reward, points));
            }));
    return new Order(orderId, customer, placed);
  }

  /** What a quote says a 20.00 order earns. */
  private int pointsQuoted(UUID customer) {
    OrderLoyalty order = request(UUID.randomUUID(), customer, "20.00", null, 0);
    return as(() ->
            quotes.quote(
                new QuoteRequest(
                    customer, location, ZONE, order.lines(), order.subtotalAfterCoupon(), null, 0)))
        .earn()
        .total();
  }

  private OrderLoyalty request(
      UUID orderId, UUID customer, String subtotal, UUID reward, int points) {
    Money amount = usd(subtotal);
    return new OrderLoyalty(
        orderId,
        customer,
        location,
        ZONE,
        List.of(new PricedLine(UUID.randomUUID(), 1, amount, amount)),
        amount,
        reward,
        points);
  }

  private void insertOrder(UUID orderId, UUID customer, String subtotal) {
    jdbc.sql(
            """
            insert into orders (id, tenant_id, location_id, order_number, customer_id, guest_name,
                                guest_email, guest_phone, fulfillment, payment_method, currency,
                                tax_rate, subtotal, tax, total, placed_at)
            values (:id, :tenant, :location, :number, :customer, :guestName, :guestEmail,
                    :guestPhone, 'PICKUP', 'ONLINE', 'USD', 0, :subtotal, 0, :subtotal, now())
            """)
        .param("id", orderId)
        .param("tenant", tenant.getId())
        .param("location", location)
        .param("number", TestData.hex(12))
        .param("customer", customer)
        .param("guestName", customer == null ? TestData.fullName() : null)
        .param("guestEmail", customer == null ? TestData.email() : null)
        .param("guestPhone", customer == null ? "+15555550100" : null)
        .param("subtotal", new BigDecimal(subtotal))
        .update();
  }

  /** Points from an earlier, unrelated source, so a member has a balance to spend. */
  private void give(UUID member, int points) {
    as(() ->
        ledger.post(
            LedgerPosting.of(
                ledger.memberFor(member).getId(),
                LedgerEntry.Type.EARN,
                points,
                LedgerEntry.Source.ORDER,
                UUID.randomUUID())));
  }

  /** A reward of 5.00 off for 100 points, with an optional cap on redemptions. */
  private UUID reward(Integer maxRedemptions) {
    return as(() ->
        rewards
            .create(
                new LoyaltyReward.Details(
                    TestData.title(),
                    null,
                    null,
                    Reward.Type.AMOUNT_OFF,
                    100,
                    null,
                    new BigDecimal("5.00"),
                    null,
                    null,
                    null,
                    null,
                    Set.of(),
                    null,
                    null,
                    maxRedemptions,
                    null,
                    true,
                    0))
            .id());
  }

  private UUID campaign(Campaign.Type type, int bonus) {
    return campaigns
        .create(
            new LoyaltyCampaign.Details(
                TestData.title(),
                null,
                type,
                null,
                bonus,
                Set.of(),
                Set.of(),
                Set.of(),
                null,
                null,
                null,
                true),
            user())
        .id();
  }

  private int balance(UUID user) {
    return jdbc.sql("select coalesce(max(balance), 0) from loyalty_members where user_id = :user")
        .param("user", user)
        .query(Integer.class)
        .single();
  }

  private UUID storedTier(UUID user) {
    return jdbc.sql("select tier_id from loyalty_members where user_id = :user")
        .param("user", user)
        .query(UUID.class)
        .single();
  }

  private List<String> tierChanges(UUID user) {
    return jdbc.sql(
            """
            select c.reason from loyalty_tier_changes c
              join loyalty_members m on m.id = c.member_id
             where m.user_id = :user
             order by c.created_at
            """)
        .param("user", user)
        .query(String.class)
        .list();
  }

  /** The order's ledger rows, points by type. */
  private Map<String, Integer> rows(UUID orderId) {
    return jdbc
        .sql(
            """
            select entry_type, sum(points)::int as points from loyalty_ledger_entries
             where order_id = :order group by entry_type
            """)
        .param("order", orderId)
        .query((row, number) -> Map.entry(row.getString("entry_type"), row.getInt("points")))
        .list()
        .stream()
        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  /** Reversal rows of an order that point at no row of the same order. */
  private long unpairedReversals(UUID orderId) {
    return jdbc.sql(
            """
            select count(*) from loyalty_ledger_entries r
             where r.order_id = :order
               and r.entry_type in ('REDEEM_REVERSAL', 'EARN_REVERSAL', 'SIGNUP_BONUS_REVERSAL')
               and not exists (select 1 from loyalty_ledger_entries o
                                where o.id = r.reverses_entry_id and o.order_id = :order)
            """)
        .param("order", orderId)
        .query(Long.class)
        .single();
  }

  /** A member's points that count toward a tier, from every ledger row that counts. */
  private int qualifyingPoints(UUID user) {
    return jdbc.sql(
            """
            select coalesce(sum(e.points), 0) from loyalty_ledger_entries e
              join loyalty_members m on m.id = e.member_id
             where m.user_id = :user
               and e.entry_type in ('EARN', 'CAMPAIGN_BONUS', 'BIRTHDAY_BONUS', 'EARN_REVERSAL',
                                    'OWED_RECOVERY')
            """)
        .param("user", user)
        .query(Integer.class)
        .single();
  }

  private long loyaltyOrderCount() {
    return jdbc.sql("select count(*) from loyalty_orders where tenant_id = :tenant")
        .param("tenant", tenant.getId())
        .query(Long.class)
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

  private static void assertRefused(Runnable work, String code) {
    assertThatThrownBy(work::run)
        .isInstanceOf(DomainException.class)
        .extracting(thrown -> ((DomainException) thrown).code().name())
        .isEqualTo(code);
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }

  private <T> T as(Supplier<T> work) {
    return TwoTenants.as(tenant, work);
  }

  /** Runs two pieces of work at once, and returns each result or loyalty refusal. */
  private static List<Object> race(Callable<Object> first, Callable<Object> second)
      throws Exception {
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      List<Future<Object>> futures = new ArrayList<>();
      for (Callable<Object> work : List.of(first, second)) {
        futures.add(
            pool.submit(() -> {
              start.await();
              try {
                return work.call();
              } catch (DomainException refused) {
                return refused;
              }
            }));
      }
      start.countDown();
      List<Object> outcomes = new ArrayList<>();
      for (Future<Object> future : futures) {
        outcomes.add(future.get(30, TimeUnit.SECONDS));
      }
      return outcomes;
    } finally {
      pool.shutdownNow();
    }
  }
}
