package dev.manish.dishpatch.loyalty.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import dev.manish.dishpatch.loyalty.domain.EarnBreakdown.Kind;
import dev.manish.dishpatch.loyalty.domain.EarnBreakdown.Row;
import dev.manish.dishpatch.shared.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/** Table-driven checks of each earn rule on its own, then of the rules together. */
class EarnRulesTest {

  // A Wednesday at noon in New York.
  private static final Instant NOW = Instant.parse("2027-03-17T16:00:00Z");
  private static final ZoneId ZONE = ZoneId.of("America/New_York");
  private static final UUID LOCATION = UUID.randomUUID();
  private static final UUID BURGER = UUID.randomUUID();
  private static final UUID COLA = UUID.randomUUID();
  private static final List<OrderSnapshot.Line> LINES =
      List.of(
          new OrderSnapshot.Line(BURGER, 2, usd("9.50")),
          new OrderSnapshot.Line(COLA, 1, usd("2.50")));

  @ParameterizedTest(name = "paid {0} less {1} at {2}/$, tiers {3}, tier x{4} -> {5}")
  @CsvSource(
      textBlock =
          """
          # after coupon, loyalty discount, points per dollar, tiers on, tier multiplier, points, label
          20.00, 0.00, 1,    false, ,     20, Order points
          19.99, 0.00, 1,    false, ,     19, Order points
          10.50, 0.00, 1.5,  false, ,     15, Order points
          10.00, 2.50, 1,    false, ,      7, Order points
          5.00,  8.00, 1,    false, ,      0,
          0.99,  0.00, 1,    false, ,      0,
          20.00, 0.00, 0,    false, ,      0,
          20.00, 0.00, 1,    true,  1.5,  30, Gold 1.5x
          19.99, 0.00, 1,    true,  1.25, 23, Gold 1.25x
          20.00, 0.00, 1,    true,  1,    20, Order points
          20.00, 0.00, 1,    false, 2,    20, Order points
          20.00, 0.00, 1,    true,  ,     20, Order points
          """)
  void baseEarn_floorsThePaidAmountThenTheTierMultiplier(
      String afterCoupon,
      String loyaltyDiscount,
      String pointsPerDollar,
      boolean tiersEnabled,
      String tierMultiplier,
      int points,
      String label) {
    EarnRules.Input input =
        new EarnRules.Input(
            order(afterCoupon, loyaltyDiscount),
            terms(pointsPerDollar, tiersEnabled),
            Optional.ofNullable(tierMultiplier).map(m -> tier("Gold", 500, m)),
            List.of(),
            false);

    List<Row> rows = new BaseEarn().award(input, EarnBreakdown.NONE);

    if (points == 0) {
      assertThat(rows).isEmpty();
    } else {
      assertThat(rows).containsExactly(new Row(Kind.EARN, points, null, label));
    }
  }

  @ParameterizedTest(name = "earn on {0} with tier x{1}, multipliers {2} -> +{3}")
  @CsvSource(
      textBlock =
          """
          # paid, tier multiplier (blank: none), live multiplier campaigns, extra points
          20.00, ,    2,         20
          20.00, ,    1.5|3,     40
          19.00, ,    1.25,       4
          20.00, 1.5, 2,         30
          0.50,  ,    2,          0
          1.00,  ,    1.1,        0
          """)
  void multiplierCampaign_addsOnlyTheBestOnTopOfTheTierPoints(
      String paid, String tierMultiplier, String multipliers, int extra) {
    List<Campaign> campaigns =
        Arrays.stream(multipliers.split("\\|")).map(m -> multiplier(m, true)).toList();
    EarnRules.Input input =
        new EarnRules.Input(
            order(paid, "0.00"),
            terms("1", true),
            Optional.ofNullable(tierMultiplier).map(m -> tier("Gold", 500, m)),
            campaigns,
            false);
    EarnBreakdown base = EarnBreakdown.NONE.plus(new BaseEarn().award(input, EarnBreakdown.NONE));

    List<Row> rows = new MultiplierCampaignBonus().award(input, base);

    assertThat(rows.stream().mapToInt(Row::points).sum()).isEqualTo(extra);
    assertThat(rows).hasSizeLessThanOrEqualTo(1);
  }

  @Test
  void multiplierCampaign_breaksTiesByTheSmallerId() {
    Campaign first = campaign(new UUID(0, 1), Campaign.Type.MULTIPLIER, "2", null, Set.of(), true);
    Campaign second = campaign(new UUID(0, 2), Campaign.Type.MULTIPLIER, "2", null, Set.of(), true);
    EarnRules.Input input =
        new EarnRules.Input(
            order("10.00", "0.00"),
            terms("1", false),
            Optional.empty(),
            List.of(second, first),
            false);

    EarnBreakdown breakdown = EarnRules.calculate(input);

    assertThat(breakdown.rows().get(1).campaignId()).isEqualTo(first.id());
  }

  @ParameterizedTest(name = "{0} points per unit of {1} -> {2}")
  @CsvSource(
      textBlock =
          """
          # bonus, items (BURGER, COLA, OTHER), points
          10, BURGER,        20
          5,  BURGER|COLA,   15
          10, OTHER,          0
          7,  COLA|OTHER,     7
          """)
  void itemCampaign_paysItsBonusForEachUnitOfItsItems(int bonus, String items, int points) {
    Set<UUID> ids =
        Arrays.stream(items.split("\\|"))
            .map(name ->
                switch (name) {
                  case "BURGER" -> BURGER;
                  case "COLA" -> COLA;
                  default -> UUID.randomUUID();
                })
            .collect(Collectors.toSet());
    Campaign campaign =
        campaign(UUID.randomUUID(), Campaign.Type.ITEM_BONUS, null, bonus, ids, true);

    List<Row> rows =
        new ItemCampaignBonus().award(input(List.of(campaign), true), EarnBreakdown.NONE);

    assertThat(rows.stream().mapToInt(Row::points).sum()).isEqualTo(points);
  }

  @Test
  void itemCampaign_addsEveryCampaignThatApplies_inIdOrder() {
    Campaign later =
        campaign(new UUID(0, 9), Campaign.Type.ITEM_BONUS, null, 3, Set.of(COLA), true);
    Campaign earlier =
        campaign(new UUID(0, 1), Campaign.Type.ITEM_BONUS, null, 10, Set.of(BURGER), true);

    List<Row> rows =
        new ItemCampaignBonus().award(input(List.of(later, earlier), false), EarnBreakdown.NONE);

    assertThat(rows)
        .extracting(Row::campaignId, Row::points)
        .containsExactly(tuple(earlier.id(), 20), tuple(later.id(), 3));
  }

  @ParameterizedTest(name = "first order {0}, bonuses {1} -> {2}")
  @CsvSource(
      textBlock =
          """
          # first order, first-order campaign bonuses (blank: none), points
          true,  50|100, 100
          true,  75,      75
          false, 50|100,   0
          true,  ,         0
          """)
  void firstOrderCampaign_paysTheBiggestBonusOnTheFirstOrderOnly(
      boolean firstOrder, String bonuses, int points) {
    List<Campaign> campaigns =
        bonuses == null
            ? List.of()
            : Arrays.stream(bonuses.split("\\|"))
                .map(b ->
                    campaign(
                        UUID.randomUUID(),
                        Campaign.Type.FIRST_ORDER,
                        null,
                        Integer.parseInt(b),
                        Set.of(),
                        true))
                .toList();

    List<Row> rows =
        new FirstOrderCampaignBonus().award(input(campaigns, firstOrder), EarnBreakdown.NONE);

    assertThat(rows.stream().mapToInt(Row::points).sum()).isEqualTo(points);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("combinedScenarios")
  void calculate_combinesTheRulesInOrder(
      String scenario, EarnRules.Input input, List<Integer> points, int total) {
    EarnBreakdown breakdown = EarnRules.calculate(input);

    assertThat(breakdown.rows()).extracting(Row::points).containsExactlyElementsOf(points);
    assertThat(breakdown.total()).isEqualTo(total);
  }

  static Stream<Arguments> combinedScenarios() {
    Tier gold = tier("Gold", 500, "1.5");
    Campaign doubleDays = multiplier("2", true);
    Campaign paused = multiplier("3", false);
    Campaign burgerBonus =
        campaign(UUID.randomUUID(), Campaign.Type.ITEM_BONUS, null, 10, Set.of(BURGER), true);
    Campaign welcome =
        campaign(UUID.randomUUID(), Campaign.Type.FIRST_ORDER, null, 100, Set.of(), true);
    Campaign smallWelcome =
        campaign(UUID.randomUUID(), Campaign.Type.FIRST_ORDER, null, 50, Set.of(), true);
    Campaign birthday =
        campaign(UUID.randomUUID(), Campaign.Type.BIRTHDAY, null, 500, Set.of(), true);
    Campaign goldOnly =
        new Campaign(
            UUID.randomUUID(),
            "Gold double",
            Campaign.Type.MULTIPLIER,
            new BigDecimal("2"),
            null,
            Set.of(),
            Set.of(),
            Set.of(),
            null,
            null,
            gold,
            true,
            false);
    List<Campaign> all = List.of(doubleDays, paused, burgerBonus, welcome, smallWelcome, birthday);
    return Stream.of(
        Arguments.of(
            "member on their first order: tier, best multiplier, item bonus, biggest welcome",
            new EarnRules.Input(
                order("25.00", "0.00"), terms("2", true), Optional.of(gold), all, true),
            // 25 x 2 = 50, x 1.5 = 75; double adds 75; 2 burgers x 10; welcome 100.
            List.of(75, 75, 20, 100),
            270),
        Arguments.of(
            "member on a later order with points spent",
            new EarnRules.Input(
                order("25.00", "5.00"), terms("1", true), Optional.of(gold), all, false),
            // 20 x 1 = 20, x 1.5 = 30; double adds 30; 2 burgers x 10.
            List.of(30, 30, 20),
            80),
        Arguments.of(
            "guest: no tier, no welcome, no tier-only campaign",
            new EarnRules.Input(
                order("25.00", "0.00"),
                terms("1", true),
                Optional.empty(),
                List.of(goldOnly, burgerBonus, welcome),
                false),
            List.of(25, 20),
            45),
        Arguments.of(
            "order fully paid with points earns nothing, campaigns included",
            new EarnRules.Input(
                order("25.00", "25.00"), terms("1", false), Optional.empty(), all, true),
            List.of(),
            0),
        Arguments.of(
            "no campaigns, no tier",
            new EarnRules.Input(
                order("12.34", "0.00"), terms("1", false), Optional.of(gold), List.of(), true),
            List.of(12),
            12));
  }

  @Test
  void breakdown_reportsTheOrderPointsAndRefusesEmptyOrUnlinkedRows() {
    EarnBreakdown breakdown =
        EarnBreakdown.NONE.plus(
            List.of(
                new Row(Kind.EARN, 30, null, "Order points"),
                new Row(Kind.CAMPAIGN_BONUS, 5, UUID.randomUUID(), "Double days")));

    assertThat(breakdown.orderPoints()).isEqualTo(30);
    assertThat(breakdown.total()).isEqualTo(35);
    assertThatThrownBy(() -> new Row(Kind.EARN, 0, null, "Order points"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new Row(Kind.CAMPAIGN_BONUS, 5, null, "Bonus"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new Row(Kind.EARN, 5, UUID.randomUUID(), "Order points"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void orderSnapshot_refusesNegativeAmountsMixedCurrenciesAndBadLines() {
    assertThatThrownBy(() -> order("-1.00", "0.00")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> order("1.00", "-1.00")).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new OrderSnapshot(LOCATION, ZONE, NOW, usd("1.00"), Money.of("0.00", "EUR"), List.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OrderSnapshot.Line(BURGER, 0, usd("9.50")))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new OrderSnapshot.Line(BURGER, 1, usd("-0.01")))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static EarnRules.Input input(List<Campaign> campaigns, boolean firstOrder) {
    return new EarnRules.Input(
        order("20.00", "0.00"), terms("1", false), Optional.empty(), campaigns, firstOrder);
  }

  static OrderSnapshot order(String afterCoupon, String loyaltyDiscount) {
    return new OrderSnapshot(LOCATION, ZONE, NOW, usd(afterCoupon), usd(loyaltyDiscount), LINES);
  }

  static ProgramTerms terms(String pointsPerDollar, boolean tiersEnabled) {
    return new ProgramTerms(
        new BigDecimal(pointsPerDollar),
        true,
        100,
        new BigDecimal("5.00"),
        100,
        50,
        tiersEnabled,
        12,
        false,
        12);
  }

  static Tier tier(String name, int minPoints, String multiplier) {
    return new Tier(UUID.randomUUID(), name, minPoints, new BigDecimal(multiplier), true);
  }

  private static Campaign multiplier(String multiplier, boolean active) {
    return campaign(
        UUID.randomUUID(), Campaign.Type.MULTIPLIER, multiplier, null, Set.of(), active);
  }

  private static Campaign campaign(
      UUID id,
      Campaign.Type type,
      String multiplier,
      Integer bonus,
      Set<UUID> items,
      boolean active) {
    return new Campaign(
        id,
        "%s %s".formatted(type, id),
        type,
        multiplier == null ? null : new BigDecimal(multiplier),
        bonus,
        items,
        Set.of(),
        Set.of(),
        null,
        null,
        null,
        active,
        false);
  }

  static Money usd(String amount) {
    return Money.of(amount, "USD");
  }
}
