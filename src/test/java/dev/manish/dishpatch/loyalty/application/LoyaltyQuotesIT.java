package dev.manish.dishpatch.loyalty.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.loyalty.LoyaltyQuotes;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes.PricedLine;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes.Quote;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes.QuoteRequest;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes.RewardOption;
import dev.manish.dishpatch.loyalty.LoyaltyQuotes.Unavailable;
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
import dev.manish.dishpatch.shared.web.IfMatch;
import dev.manish.dishpatch.support.PostgresContainerConfiguration;
import dev.manish.dishpatch.support.TestData;
import dev.manish.dishpatch.support.TestLocations;
import dev.manish.dishpatch.support.TwoTenants;
import java.math.BigDecimal;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Checkout quotes against the real schema (KAN-122): guests earn without a tier or a first-order
 * bonus, members see their balance, tier, rewards and pay-with-points limits, an invalid choice is
 * reported rather than thrown and priced without, a member who left earns and spends nothing, a
 * program that is off or runs elsewhere gives nothing, and a quote makes no member.
 *
 * <p>The program: 1 point per dollar, blocks of 100 points worth 5.00 up to half the order, a Gold
 * tier at 500 points with 1.5x, a 2x campaign for Gold, 10 points per burger and a 50 point
 * first-order bonus. The member holds 600 points, so is Gold. The cart is 40.00 after the coupon
 * with two burgers at 9.50.
 */
@SpringBootTest
@Import(PostgresContainerConfiguration.class)
class LoyaltyQuotesIT {

  private static final ZoneId ZONE = ZoneId.of("America/Chicago");
  private static final ProgramTerms TERMS =
      new ProgramTerms(
          BigDecimal.ONE, true, 100, new BigDecimal("5.00"), 100, 50, true, 12, false, 12);

  @Autowired private LoyaltyQuotes quotes;
  @Autowired private LoyaltyProgramSettings settings;
  @Autowired private LoyaltyTiers tiers;
  @Autowired private LoyaltyRewards rewards;
  @Autowired private LoyaltyCampaigns campaigns;
  @Autowired private LoyaltyMembership membership;
  @Autowired private LoyaltyLedger ledger;
  @Autowired private TenantRepository tenantRepository;
  @Autowired private DataSource dataSource;

  private JdbcClient jdbc;
  private TwoTenants tenants;
  private Tenant tenant;
  private UUID location;
  private UUID burger;
  private UUID fries;
  private UUID member;
  private UUID gold;
  private Map<String, UUID> catalog;

  @BeforeEach
  void setUp() {
    jdbc = JdbcClient.create(dataSource);
    tenants =
        TwoTenants.create(
            tenantRepository, "lyq-%s".formatted(UUID.randomUUID().toString().substring(0, 8)));
    tenant = tenants.owner();
    location = TestLocations.insert(jdbc, tenant.getId());
    final UUID elsewhere = TestLocations.insert(jdbc, tenant.getId());
    burger = menuItem(tenant);
    fries = menuItem(tenant);
    member = user(tenant);
    as(() -> settings.replace(IfMatch.require("\"0\""), true, 0, TERMS, Set.of()));
    gold =
        as(() ->
            tiers
                .create(
                    new LoyaltyTiers.TierDraft(
                        "Gold", 500, new BigDecimal("1.50"), TestData.title(), true))
                .id());
    as(() -> campaign(Campaign.Type.MULTIPLIER, new BigDecimal("2.00"), null, Set.of(), gold));
    as(() -> campaign(Campaign.Type.ITEM_BONUS, null, 10, Set.of(burger), null));
    as(() -> campaign(Campaign.Type.FIRST_ORDER, null, 50, Set.of(), null));
    catalog =
        Map.of(
            "fiveOff", as(() -> reward(Reward.Type.AMOUNT_OFF, 100, null, true, Set.of())),
            "freeBurger", as(() -> reward(Reward.Type.FREE_ITEM, 100, burger, true, Set.of())),
            "freeFries", as(() -> reward(Reward.Type.FREE_ITEM, 100, fries, true, Set.of())),
            "big", as(() -> reward(Reward.Type.AMOUNT_OFF, 1000, null, true, Set.of())),
            "paused", as(() -> reward(Reward.Type.AMOUNT_OFF, 100, null, false, Set.of())),
            "elsewhere",
                as(() -> reward(Reward.Type.AMOUNT_OFF, 100, null, true, Set.of(elsewhere))));
    as(() ->
        ledger.post(
            LedgerPosting.of(
                ledger.memberFor(member).getId(),
                LedgerEntry.Type.EARN,
                600,
                LedgerEntry.Source.ORDER,
                UUID.randomUUID())));
  }

  @Test
  void guest_earnsWithoutTierOrFirstOrderBonus_andCannotSpend() {
    Quote quote = quote(null, null, 0, true);

    assertThat(quote.enabled()).isTrue();
    assertThat(quote.member()).isNull();
    assertThat(quote.rewards()).isEmpty();
    assertThat(quote.payWithPoints()).isNull();
    assertThat(quote.selection()).isNull();
    // 40 base points and 10 for each of two burgers; the Gold campaign and first order are not.
    assertThat(quote.earn().total()).isEqualTo(60);
    assertThat(quote.earn().rows()).extracting("kind").containsExactly("EARN", "CAMPAIGN_BONUS");

    assertThat(quote(null, null, 200, true).selection().error())
        .isEqualTo(Unavailable.SIGN_IN_REQUIRED);
  }

  @Test
  void member_seesBalanceTierRewardsAndLimits_andEarnsWithEveryRule() {
    Quote quote = quote(member, null, 0, true);

    assertThat(quote.member().balance()).isEqualTo(600);
    assertThat(quote.member().tierId()).isEqualTo(gold);
    assertThat(quote.member().earnMultiplier()).isEqualByComparingTo("1.5");
    // 40 x 1.5 = 60, doubled by the Gold campaign, 20 for burgers and 50 for the first order.
    assertThat(quote.earn().total()).isEqualTo(190);
    assertThat(quote.earn().rows().getFirst().label()).isEqualTo("Gold 1.5x");
    assertThat(quote.payWithPoints().maxPoints()).isEqualTo(400);
    assertThat(quote.payWithPoints().maxDiscount()).isEqualTo(usd("20.00"));

    Map<UUID, RewardOption> options =
        quote.rewards().stream().collect(Collectors.toMap(RewardOption::id, Function.identity()));
    assertThat(options)
        .containsOnlyKeys(
            catalog.get("fiveOff"),
            catalog.get("freeBurger"),
            catalog.get("freeFries"),
            catalog.get("big"));
    assertThat(options.get(catalog.get("fiveOff")).available()).isTrue();
    assertThat(options.get(catalog.get("fiveOff")).discount()).isEqualTo(usd("5.00"));
    assertThat(options.get(catalog.get("freeBurger")).discount()).isEqualTo(usd("9.50"));
    assertThat(options.get(catalog.get("freeFries")).reason())
        .isEqualTo(Unavailable.NOTHING_TO_DISCOUNT);
    assertThat(options.get(catalog.get("big")).reason()).isEqualTo(Unavailable.NOT_ENOUGH_POINTS);
  }

  @Test
  void validChoice_takesItsDiscount_andTheOrderEarnsOnWhatIsPaid() {
    Quote points = quote(member, null, 200, false);
    assertThat(points.selection().error()).isNull();
    assertThat(points.selection().discount()).isEqualTo(usd("10.00"));
    // 30 paid x 1.5 = 45, doubled, plus 20 for burgers.
    assertThat(points.earn().total()).isEqualTo(110);

    Quote reward = quote(member, catalog.get("fiveOff"), 0, false);
    assertThat(reward.selection().rewardId()).isEqualTo(catalog.get("fiveOff"));
    assertThat(reward.selection().discount()).isEqualTo(usd("5.00"));
    // 35 paid x 1.5 = 52 rounded down, doubled, plus 20 for burgers.
    assertThat(reward.earn().total()).isEqualTo(124);
  }

  @Test
  void invalidChoice_isReported_andTheOrderIsPricedWithoutIt() {
    assertThat(error(quote(member, catalog.get("fiveOff"), 200, false)))
        .isEqualTo(Unavailable.REWARD_AND_POINTS);
    assertThat(error(quote(member, UUID.randomUUID(), 0, false)))
        .isEqualTo(Unavailable.REWARD_UNKNOWN);
    assertThat(error(quote(member, catalog.get("paused"), 0, false)))
        .isEqualTo(Unavailable.NOT_AVAILABLE);
    assertThat(error(quote(member, catalog.get("elsewhere"), 0, false)))
        .isEqualTo(Unavailable.WRONG_LOCATION);
    assertThat(error(quote(member, catalog.get("freeFries"), 0, false)))
        .isEqualTo(Unavailable.NOTHING_TO_DISCOUNT);
    assertThat(error(quote(member, catalog.get("big"), 0, false)))
        .isEqualTo(Unavailable.NOT_ENOUGH_POINTS);
    assertThat(error(quote(member, null, -100, false))).isEqualTo(Unavailable.POINTS_NOT_POSITIVE);
    assertThat(error(quote(member, null, 150, false))).isEqualTo(Unavailable.POINTS_NOT_IN_BLOCKS);
    assertThat(error(quote(member, null, 700, false))).isEqualTo(Unavailable.NOT_ENOUGH_POINTS);
    assertThat(error(quote(member, null, 500, false))).isEqualTo(Unavailable.POINTS_OVER_LIMIT);

    Quote refused = quote(member, null, 500, false);
    assertThat(refused.selection().discount()).isEqualTo(usd("0.00"));
    assertThat(refused.earn().total()).isEqualTo(quote(member, null, 0, false).earn().total());
  }

  @Test
  void memberWhoLeft_earnsAndSpendsNothing() {
    as(() -> membership.leave(member));

    Quote quote = quote(member, null, 200, true);

    assertThat(quote.member().left()).isTrue();
    assertThat(quote.member().balance()).isEqualTo(600);
    assertThat(quote.rewards()).isEmpty();
    assertThat(quote.payWithPoints()).isNull();
    assertThat(quote.selection().error()).isEqualTo(Unavailable.MEMBERSHIP_LEFT);
    assertThat(quote.earn().total()).isZero();
  }

  @Test
  void programOffOrElsewhere_givesNothing() {
    UUID elsewhere = TestLocations.insert(jdbc, tenant.getId());
    as(() -> settings.replace(IfMatch.require("\"1\""), true, 0, TERMS, Set.of(elsewhere)));

    Quote quote = quote(member, catalog.get("fiveOff"), 0, true);

    assertThat(quote.enabled()).isFalse();
    assertThat(quote.member()).isNull();
    assertThat(quote.earn().total()).isZero();
    assertThat(quote.selection().error()).isEqualTo(Unavailable.PROGRAM_OFF);
  }

  @Test
  void quote_makesNoMember_andSeesOnlyItsOwnRestaurant() {
    UUID newcomer = user(tenant);

    Quote quote = quote(newcomer, null, 0, true);

    assertThat(quote.member().balance()).isZero();
    assertThat(quote.member().tierId()).isNull();
    assertThat(
            jdbc.sql("select count(*) from loyalty_members where user_id = :user")
                .param("user", newcomer)
                .query(Long.class)
                .single())
        .isZero();

    Quote other =
        TwoTenants.as(
            tenants.other(),
            () ->
                quotes.quote(
                    new QuoteRequest(null, location, ZONE, cart(), usd("40.00"), null, 0, true)));
    assertThat(other.enabled()).isFalse();
  }

  private Quote quote(UUID customer, UUID reward, int points, boolean firstOrder) {
    return as(() ->
        quotes.quote(
            new QuoteRequest(
                customer, location, ZONE, cart(), usd("40.00"), reward, points, firstOrder)));
  }

  private List<PricedLine> cart() {
    return List.of(
        new PricedLine(burger, 2, usd("9.50"), usd("19.00")),
        new PricedLine(UUID.randomUUID(), 1, usd("21.00"), usd("21.00")));
  }

  private static Unavailable error(Quote quote) {
    return quote.selection().error();
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }

  private <T> T as(Supplier<T> work) {
    return TwoTenants.as(tenant, work);
  }

  /** A reward of 5.00 off, or a free item, made through the owners' service. */
  private UUID reward(Reward.Type type, int cost, UUID item, boolean active, Set<UUID> locations) {
    return rewards
        .create(
            new LoyaltyReward.Details(
                TestData.title(),
                null,
                null,
                type,
                cost,
                item,
                type == Reward.Type.AMOUNT_OFF ? new BigDecimal("5.00") : null,
                null,
                null,
                null,
                null,
                locations,
                null,
                null,
                null,
                null,
                active,
                0))
        .id();
  }

  private UUID campaign(
      Campaign.Type type, BigDecimal multiplier, Integer bonus, Set<UUID> items, UUID minTier) {
    return campaigns
        .create(
            new LoyaltyCampaign.Details(
                TestData.title(),
                null,
                type,
                multiplier,
                bonus,
                items,
                Set.of(),
                Set.of(),
                null,
                null,
                minTier,
                true),
            member)
        .id();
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

  private UUID menuItem(Tenant owner) {
    UUID category = UUID.randomUUID();
    UUID item = UUID.randomUUID();
    jdbc.sql(
            """
            insert into menu_categories (id, tenant_id, name, sort_order)
            select :id, :tenantId, :name, count(*) from menu_categories where tenant_id = :tenantId
            """)
        .param("id", category)
        .param("tenantId", owner.getId())
        .param("name", TestData.title())
        .update();
    jdbc.sql(
            """
            insert into menu_items (id, tenant_id, category_id, name, price, sort_order)
            values (:id, :tenantId, :category, :name, 9.50, 0)
            """)
        .param("id", item)
        .param("tenantId", owner.getId())
        .param("category", category)
        .param("name", TestData.title())
        .update();
    return item;
  }
}
