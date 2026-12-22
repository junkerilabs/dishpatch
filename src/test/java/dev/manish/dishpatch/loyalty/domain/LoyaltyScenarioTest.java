package dev.manish.dishpatch.loyalty.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.manish.dishpatch.shared.Money;
import dev.manish.dishpatch.support.ScenarioColumns;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.aggregator.ArgumentsAccessor;
import org.junit.jupiter.params.provider.CsvFileSource;

/**
 * The golden loyalty scenarios (KAN-133), run through the rules engine, the program's terms and the
 * reward rules: what an order earns, how many points can pay for it, and what a reward takes off.
 * Refunds and points owed (BR-015) are pinned by {@code LoyaltyOrdersIT} against the ledger.
 */
class LoyaltyScenarioTest {

  private static final String EARN = "/scenarios/loyalty/earn.csv";
  private static final String POINTS = "/scenarios/loyalty/pay-with-points.csv";
  private static final String REWARDS = "/scenarios/loyalty/reward-discounts.csv";

  private static final Instant NOW = Instant.parse("2027-03-17T16:00:00Z");
  private static final ZoneId ZONE = ZoneId.of("America/New_York");
  private static final UUID LOCATION = UUID.randomUUID();
  private static final UUID ITEM = UUID.randomUUID();
  private static final Currency USD = Currency.getInstance("USD");

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = EARN, numLinesToSkip = 1)
  void earn(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(EARN);
    int quantity = Integer.parseInt(columns.get(row, "item_quantity"));
    List<OrderSnapshot.Line> lines =
        quantity == 0 ? List.of() : List.of(new OrderSnapshot.Line(ITEM, quantity, usd("5.00")));
    OrderSnapshot order =
        new OrderSnapshot(
            LOCATION,
            ZONE,
            NOW,
            usd(columns.get(row, "after_coupon")),
            usd(columns.get(row, "loyalty_discount")),
            lines);
    boolean tiersEnabled = Boolean.parseBoolean(columns.get(row, "tiers_enabled"));
    ProgramTerms terms =
        new ProgramTerms(
            new BigDecimal(columns.get(row, "points_per_dollar")),
            true,
            100,
            new BigDecimal("5.00"),
            100,
            50,
            tiersEnabled,
            12,
            false,
            12);
    Optional<Tier> tier =
        columns
            .find(row, "tier_multiplier")
            .map(multiplier ->
                new Tier(UUID.randomUUID(), "Gold", 0, new BigDecimal(multiplier), true));
    List<Campaign> campaigns = new ArrayList<>();
    columns
        .find(row, "campaign_multiplier")
        .ifPresent(multiplier ->
            campaigns.add(campaign(Campaign.Type.MULTIPLIER, new BigDecimal(multiplier), null)));
    columns
        .find(row, "item_bonus")
        .ifPresent(bonus ->
            campaigns.add(campaign(Campaign.Type.ITEM_BONUS, null, Integer.valueOf(bonus))));
    columns
        .find(row, "first_order_bonus")
        .ifPresent(bonus ->
            campaigns.add(campaign(Campaign.Type.FIRST_ORDER, null, Integer.valueOf(bonus))));

    EarnBreakdown earned =
        EarnRules.calculate(
            new EarnRules.Input(
                order,
                terms,
                tier,
                campaigns,
                Boolean.parseBoolean(columns.get(row, "first_order"))));

    assertThat(earned.total()).isEqualTo(Integer.parseInt(columns.get(row, "expected_total")));
  }

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = POINTS, numLinesToSkip = 1)
  void payWithPoints(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(POINTS);
    ProgramTerms terms =
        new ProgramTerms(
            BigDecimal.ONE,
            true,
            Integer.parseInt(columns.get(row, "redeem_points")),
            new BigDecimal(columns.get(row, "redeem_value")),
            Integer.parseInt(columns.get(row, "min_redeem_points")),
            Integer.parseInt(columns.get(row, "max_redeem_percent")),
            false,
            12,
            false,
            12);

    int points =
        terms.maxRedeemable(
            usd(columns.get(row, "after_coupon")), Integer.parseInt(columns.get(row, "balance")));

    assertThat(points).isEqualTo(Integer.parseInt(columns.get(row, "expected_max_points")));
    assertThat(terms.valueOf(points, USD)).isEqualTo(usd(columns.get(row, "expected_max_value")));
  }

  @ParameterizedTest(name = "{0}")
  @CsvFileSource(resources = REWARDS, numLinesToSkip = 1)
  void rewardDiscounts(ArgumentsAccessor row) {
    ScenarioColumns columns = ScenarioColumns.of(REWARDS);
    Reward.Type type = Reward.Type.valueOf(columns.get(row, "type"));
    Reward reward =
        new Reward(
            UUID.randomUUID(),
            "Reward",
            type,
            100,
            type == Reward.Type.FREE_ITEM ? ITEM : null,
            columns.find(row, "amount_off").map(BigDecimal::new).orElse(null),
            columns.find(row, "percent_off").map(Integer::valueOf).orElse(null),
            columns.find(row, "max_discount").map(BigDecimal::new).orElse(null),
            null,
            null,
            Set.of(),
            null,
            null,
            null,
            null,
            true,
            false);
    List<OrderSnapshot.Line> lines =
        Boolean.parseBoolean(columns.get(row, "item_in_cart"))
            ? List.of(new OrderSnapshot.Line(ITEM, 1, usd(columns.get(row, "item_price"))))
            : List.of();
    OrderSnapshot order =
        new OrderSnapshot(
            LOCATION, ZONE, NOW, usd(columns.get(row, "after_coupon")), usd("0.00"), lines);

    assertThat(reward.discount(order)).isEqualTo(usd(columns.get(row, "expected_discount")));
  }

  private static Campaign campaign(Campaign.Type type, BigDecimal multiplier, Integer bonus) {
    return new Campaign(
        UUID.randomUUID(),
        type.name(),
        type,
        multiplier,
        bonus,
        type == Campaign.Type.ITEM_BONUS ? Set.of(ITEM) : Set.of(),
        Set.of(),
        Set.of(),
        null,
        null,
        null,
        true,
        false);
  }

  private static Money usd(String amount) {
    return Money.of(amount, "USD");
  }
}
