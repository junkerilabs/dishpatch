package dev.manish.dishpatch.loyalty.domain;

import static dev.manish.dishpatch.loyalty.domain.EarnRulesTest.usd;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Table-driven checks of who may buy a reward and what it takes off an order. */
class RewardTest {

  private static final Instant NOW = Instant.parse("2027-03-17T16:00:00Z");
  private static final UUID HERE = UUID.randomUUID();
  private static final UUID BURGER = UUID.randomUUID();
  private static final UUID COLA = UUID.randomUUID();
  private static final Tier GOLD = new Tier(UUID.randomUUID(), "Gold", 500, BigDecimal.ONE, true);
  private static final Tier SILVER = new Tier(UUID.randomUUID(), "Silver", 0, BigDecimal.ONE, true);
  private static final Tier RETIRED =
      new Tier(UUID.randomUUID(), "Retired", 900, BigDecimal.ONE, false);

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      textBlock =
          """
          # case, archived, active, starts (min), ends (min), offered at (blank: all; HERE; ELSEWHERE),
          # location given, cap, redemptions, min tier, member tier, per member, member's, balance,
          # refusal (blank: none)
          eligible,             false, true,  ,   ,  ,          true,  ,  ,  ,        ,       ,  ,  100,
          archived,             true,  true,  ,   ,  ,          true,  ,  ,  ,        ,       ,  ,  100, NOT_AVAILABLE
          paused,               false, false, ,   ,  ,          true,  ,  ,  ,        ,       ,  ,  100, NOT_AVAILABLE
          not started,          false, true,  5,  ,  ,          true,  ,  ,  ,        ,       ,  ,  100, NOT_AVAILABLE
          ended,                false, true,  ,   0, ,          true,  ,  ,  ,        ,       ,  ,  100, NOT_AVAILABLE
          in its dates,         false, true,  0,  5, ,          true,  ,  ,  ,        ,       ,  ,  100,
          offered here,         false, true,  ,   ,  HERE,      true,  ,  ,  ,        ,       ,  ,  100,
          offered elsewhere,    false, true,  ,   ,  ELSEWHERE, true,  ,  ,  ,        ,       ,  ,  100, WRONG_LOCATION
          no location given,    false, true,  ,   ,  HERE,      false, ,  ,  ,        ,       ,  ,  100, WRONG_LOCATION
          sold out,             false, true,  ,   ,  ,          true,  5, 5, ,        ,       ,  ,  100, SOLD_OUT
          one left,             false, true,  ,   ,  ,          true,  5, 4, ,        ,       ,  ,  100,
          tier too low,         false, true,  ,   ,  ,          true,  ,  ,  Gold,    Silver, ,  ,  100, TIER_REQUIRED
          tier met,             false, true,  ,   ,  ,          true,  ,  ,  Gold,    Gold,   ,  ,  100,
          retired minimum,      false, true,  ,   ,  ,          true,  ,  ,  Retired, ,       ,  ,  100,
          member limit,         false, true,  ,   ,  ,          true,  ,  ,  ,        ,       2, 2, 100, MEMBER_LIMIT
          under member limit,   false, true,  ,   ,  ,          true,  ,  ,  ,        ,       2, 1, 100,
          not enough points,    false, true,  ,   ,  ,          true,  ,  ,  ,        ,       ,  ,  99,  NOT_ENOUGH_POINTS
          sold out before tier, false, true,  ,   ,  ,          true,  1, 1, Gold,    Silver, ,  ,  0,   SOLD_OUT
          tier before limit,    false, true,  ,   ,  ,          true,  ,  ,  Gold,    Silver, 1, 1, 0,   TIER_REQUIRED
          """)
  void refusal_checksEachConditionInOrder(
      String name,
      boolean archived,
      boolean active,
      Long startsIn,
      Long endsIn,
      String offeredAt,
      boolean locationGiven,
      Integer cap,
      Integer redemptions,
      String minTier,
      String memberTier,
      Integer perMember,
      Integer memberRedemptions,
      int balance,
      Reward.Refusal refusal) {
    Reward reward =
        new Reward(
            UUID.randomUUID(),
            name,
            Reward.Type.AMOUNT_OFF,
            100,
            null,
            new BigDecimal("5.00"),
            null,
            null,
            null,
            tier(minTier),
            offeredAt == null
                ? Set.of()
                : Set.of("HERE".equals(offeredAt) ? HERE : UUID.randomUUID()),
            startsIn == null ? null : NOW.plusSeconds(startsIn * 60),
            endsIn == null ? null : NOW.plusSeconds(endsIn * 60),
            cap,
            perMember,
            active,
            archived);
    Reward.Check check =
        new Reward.Check(
            NOW,
            locationGiven ? Optional.of(HERE) : Optional.empty(),
            redemptions == null ? 0 : redemptions,
            memberRedemptions == null ? 0 : memberRedemptions,
            balance,
            Optional.ofNullable(tier(memberTier)),
            true);

    assertThat(reward.refusal(check)).isEqualTo(Optional.ofNullable(refusal));
  }

  @ParameterizedTest(name = "{0} on {1} -> {6}")
  @CsvSource(
      textBlock =
          """
          # type, subtotal after coupon, free item, amount off, percent off, max discount, discount
          FREE_ITEM,   20.00, BURGER, ,      ,    ,      8.75
          FREE_ITEM,   20.00, COLA,   ,      ,    ,      2.50
          FREE_ITEM,   20.00, OTHER,  ,      ,    ,      0.00
          FREE_ITEM,   5.00,  BURGER, ,      ,    ,      5.00
          AMOUNT_OFF,  20.00, ,       5.00,  ,    ,      5.00
          AMOUNT_OFF,  20.00, ,       25.00, ,    ,      20.00
          PERCENT_OFF, 20.33, ,       ,      15,  ,      3.04
          PERCENT_OFF, 20.00, ,       ,      50,  4.00,  4.00
          PERCENT_OFF, 10.00, ,       ,      33,  5.00,  3.30
          PERCENT_OFF, 0.00,  ,       ,      100, ,      0.00
          PERCENT_OFF, 9.99,  ,       ,      100, ,      9.99
          """)
  void discount_isCappedAtTheSubtotalAndRoundedDown(
      Reward.Type type,
      String subtotal,
      String freeItem,
      BigDecimal amountOff,
      Integer percentOff,
      BigDecimal maxDiscount,
      String discount) {
    Reward reward = reward(type, item(freeItem), amountOff, percentOff, maxDiscount, null);

    assertThat(reward.discount(order(subtotal))).isEqualTo(usd(discount));
  }

  @ParameterizedTest(name = "{0} with minimum {1} on {2} -> {3}")
  @CsvSource(
      textBlock =
          """
          # free item, minimum subtotal, subtotal after coupon, refusal (blank: none)
          BURGER, ,      20.00,
          BURGER, 20.00, 20.00,
          BURGER, 20.01, 20.00, BELOW_MIN_SUBTOTAL
          OTHER,  ,      20.00, NOTHING_TO_DISCOUNT
          BURGER, ,      0.00,  NOTHING_TO_DISCOUNT
          """)
  void orderRefusal_needsTheMinimumAndSomethingToTakeOff(
      String freeItem, BigDecimal minSubtotal, String subtotal, Reward.Refusal refusal) {
    Reward reward = reward(Reward.Type.FREE_ITEM, item(freeItem), null, null, null, minSubtotal);

    assertThat(reward.orderRefusal(order(subtotal))).isEqualTo(Optional.ofNullable(refusal));
  }

  @ParameterizedTest(name = "{0} costing {1} is refused")
  @CsvSource(
      textBlock =
          """
          # type, cost, free item, amount off, percent off
          FREE_ITEM,   0,   BURGER, ,
          FREE_ITEM,   100, ,       ,
          FREE_ITEM,   100, BURGER, 1.00,
          AMOUNT_OFF,  100, ,       ,
          AMOUNT_OFF,  100, ,       0.00,
          AMOUNT_OFF,  100, ,       1.00, 10
          PERCENT_OFF, 100, ,       ,
          PERCENT_OFF, 100, ,       ,     0
          PERCENT_OFF, 100, ,       ,     101
          """)
  void create_refusesTermsThatDoNotFitTheType(
      Reward.Type type, int cost, String freeItem, BigDecimal amountOff, Integer percentOff) {
    assertThatThrownBy(() ->
            new Reward(
                UUID.randomUUID(),
                "Bad",
                type,
                cost,
                item(freeItem),
                amountOff,
                percentOff,
                null,
                null,
                null,
                Set.of(),
                null,
                null,
                null,
                null,
                true,
                false))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void refusal_hidesOnlyRewardsTheMemberCannotGetAtAll() {
    assertThat(Reward.Refusal.values())
        .filteredOn(Reward.Refusal::hidden)
        .containsExactly(
            Reward.Refusal.NOT_AVAILABLE, Reward.Refusal.WRONG_LOCATION, Reward.Refusal.SOLD_OUT);
  }

  private static Reward reward(
      Reward.Type type,
      UUID menuItemId,
      BigDecimal amountOff,
      Integer percentOff,
      BigDecimal maxDiscount,
      BigDecimal minSubtotal) {
    return new Reward(
        UUID.randomUUID(),
        "Reward",
        type,
        100,
        menuItemId,
        amountOff,
        percentOff,
        maxDiscount,
        minSubtotal,
        null,
        Set.of(),
        null,
        null,
        null,
        null,
        true,
        false);
  }

  private static OrderSnapshot order(String subtotalAfterCoupon) {
    return new OrderSnapshot(
        HERE,
        ZoneId.of("UTC"),
        NOW,
        usd(subtotalAfterCoupon),
        usd("0.00"),
        List.of(
            new OrderSnapshot.Line(BURGER, 1, usd("9.50")),
            new OrderSnapshot.Line(COLA, 2, usd("2.50")),
            new OrderSnapshot.Line(BURGER, 1, usd("8.75"))));
  }

  private static UUID item(String name) {
    if (name == null) {
      return null;
    }
    return switch (name) {
      case "BURGER" -> BURGER;
      case "COLA" -> COLA;
      default -> UUID.randomUUID();
    };
  }

  private static Tier tier(String name) {
    if (name == null) {
      return null;
    }
    return switch (name) {
      case "Gold" -> GOLD;
      case "Silver" -> SILVER;
      default -> RETIRED;
    };
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "archived wins over everything, true, true, -1, 9, ARCHIVED",
    "past its end, false, true, -1, 0, EXPIRED",
    "every redemption taken, false, true, 1, 5, SOLD_OUT",
    "switched off, false, false, 1, 0, PAUSED",
    "not started, false, true, 2, 0, SCHEDULED",
    "offered now, false, true, 1, 4, ACTIVE"
  })
  void status_isCheckedInStaffOrder(
      String description,
      boolean archived,
      boolean active,
      int window,
      long redemptions,
      Reward.Status expected) {
    Instant now = Instant.parse("2026-12-21T10:00:00Z");
    // window -1: ended an hour ago; 1: running; 2: starts in an hour.
    Instant startsAt = window == 2 ? now.plusSeconds(3600) : now.minusSeconds(7200);
    Instant endsAt = window == -1 ? now.minusSeconds(3600) : now.plusSeconds(7200);
    Reward reward =
        new Reward(
            UUID.randomUUID(),
            "Free momo",
            Reward.Type.AMOUNT_OFF,
            100,
            null,
            new BigDecimal("2.00"),
            null,
            null,
            null,
            null,
            Set.of(),
            startsAt,
            endsAt,
            5,
            null,
            active,
            archived);

    assertThat(reward.status(now, redemptions)).as(description).isEqualTo(expected);
  }
}
