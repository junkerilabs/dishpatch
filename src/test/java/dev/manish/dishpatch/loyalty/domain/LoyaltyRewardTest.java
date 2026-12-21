package dev.manish.dishpatch.loyalty.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.support.TestData;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LoyaltyRewardTest {

  private static final Instant NOW = Instant.parse("2026-12-21T10:00:00Z");
  private static final UUID ITEM = UUID.randomUUID();
  private static final UUID DOWNTOWN = UUID.randomUUID();
  private static final UUID UPTOWN = UUID.randomUUID();

  @Test
  void details_keepOnlyTheValueOfTheType() {
    LoyaltyReward.Details details =
        details(Reward.Type.PERCENT_OFF, ITEM, new BigDecimal("5.00"), 10, Set.of());

    assertThat(details.menuItemId()).isNull();
    assertThat(details.amountOff()).isNull();
    assertThat(details.percentOff()).isEqualTo(10);
    assertThat(details.maxDiscount()).isEqualByComparingTo("4.00");
    LoyaltyReward.Details item =
        details(Reward.Type.FREE_ITEM, ITEM, new BigDecimal("5.00"), 10, Set.of());
    assertThat(item.amountOff()).isNull();
    assertThat(item.percentOff()).isNull();
    assertThat(item.maxDiscount()).isNull();
  }

  @Test
  void details_withoutTheValueOfTheTypeOrWithDatesOutOfOrder_areRefused() {
    assertThatThrownBy(() -> details(Reward.Type.AMOUNT_OFF, ITEM, null, 10, Set.of()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new LoyaltyReward.Details(
                TestData.title(),
                null,
                null,
                Reward.Type.FREE_ITEM,
                100,
                ITEM,
                null,
                null,
                null,
                null,
                null,
                Set.of(),
                NOW,
                NOW,
                null,
                null,
                true,
                0))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void update_replacesTheDetailsAndKeepsLocationsThatStay() {
    LoyaltyReward reward =
        LoyaltyReward.create(details(Reward.Type.FREE_ITEM, ITEM, null, null, Set.of(DOWNTOWN)));

    reward.update(
        details(Reward.Type.AMOUNT_OFF, null, new BigDecimal("3.00"), null, Set.of(UPTOWN)));

    assertThat(reward.details().type()).isEqualTo(Reward.Type.AMOUNT_OFF);
    assertThat(reward.details().amountOff()).isEqualByComparingTo("3");
    assertThat(reward.details().locationIds()).containsExactly(UPTOWN);
  }

  @Test
  void archiveAndRestore_bringItBackPaused_andArchivedRewardsCannotChange() {
    LoyaltyReward reward =
        LoyaltyReward.create(details(Reward.Type.FREE_ITEM, ITEM, null, null, Set.of()));

    reward.archive(NOW);
    reward.archive(NOW.plusSeconds(1));

    assertThat(reward.getArchivedAt()).contains(NOW);
    assertThatThrownBy(
            () -> reward.update(details(Reward.Type.FREE_ITEM, ITEM, null, null, Set.of())))
        .isInstanceOf(IllegalStateException.class);
    reward.restore();
    assertThat(reward.isArchived()).isFalse();
    assertThat(reward.details().active()).isFalse();
  }

  private static LoyaltyReward.Details details(
      Reward.Type type, UUID item, BigDecimal amount, Integer percent, Set<UUID> locations) {
    return new LoyaltyReward.Details(
        TestData.title(),
        null,
        null,
        type,
        100,
        item,
        amount,
        percent,
        new BigDecimal("4.00"),
        null,
        null,
        locations,
        null,
        null,
        null,
        null,
        true,
        0);
  }
}
