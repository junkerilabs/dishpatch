package dev.manish.dishpatch.loyalty.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.support.TestData;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LoyaltyCampaignTest {

  private static final Instant NOW = Instant.parse("2026-12-21T10:00:00Z");
  private static final UUID ITEM = UUID.randomUUID();
  private static final UUID OTHER_ITEM = UUID.randomUUID();
  private static final UUID DOWNTOWN = UUID.randomUUID();
  private static final UUID STAFF = UUID.randomUUID();

  @Test
  void details_keepOnlyTheValuesOfTheType() {
    LoyaltyCampaign.Details multiplier = details(Campaign.Type.MULTIPLIER, new BigDecimal("2"), 50);
    LoyaltyCampaign.Details birthday = details(Campaign.Type.BIRTHDAY, new BigDecimal("2"), 50);
    LoyaltyCampaign.Details firstOrder = details(Campaign.Type.FIRST_ORDER, null, 50);

    assertThat(multiplier.bonusPoints()).isNull();
    assertThat(multiplier.menuItemIds()).isEmpty();
    assertThat(multiplier.daysOfWeek()).containsExactly(DayOfWeek.MONDAY);
    assertThat(birthday.multiplier()).isNull();
    assertThat(birthday.daysOfWeek()).isEmpty();
    assertThat(birthday.locationIds()).isEmpty();
    assertThat(firstOrder.menuItemIds()).isEmpty();
    assertThat(firstOrder.locationIds()).containsExactly(DOWNTOWN);
  }

  @Test
  void details_withoutTheValueOfTheType_areRefused() {
    assertThatThrownBy(() -> details(Campaign.Type.MULTIPLIER, BigDecimal.ONE, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> details(Campaign.Type.MULTIPLIER, new BigDecimal("10.01"), null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> details(Campaign.Type.FIRST_ORDER, null, null))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            new LoyaltyCampaign.Details(
                TestData.title(),
                null,
                Campaign.Type.ITEM_BONUS,
                null,
                5,
                Set.of(),
                Set.of(),
                Set.of(),
                null,
                null,
                null,
                true))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void create_keepsTheCreator_andTheRulesSeeTheSameCampaign() {
    LoyaltyCampaign campaign =
        LoyaltyCampaign.create(details(Campaign.Type.ITEM_BONUS, null, 25), STAFF);

    assertThat(campaign.getCreatedBy()).contains(STAFF);
    LoyaltyCampaign.Details details = campaign.details();
    assertThat(details.menuItemIds()).containsExactly(ITEM);
    assertThat(details.daysOfWeek()).containsExactly(DayOfWeek.MONDAY);
    assertThat(details.locationIds()).containsExactly(DOWNTOWN);
  }

  @Test
  void update_swapsItemsButKeepsThoseThatStay() {
    LoyaltyCampaign campaign =
        LoyaltyCampaign.create(details(Campaign.Type.ITEM_BONUS, null, 25), STAFF);

    campaign.update(
        new LoyaltyCampaign.Details(
            TestData.title(),
            null,
            Campaign.Type.ITEM_BONUS,
            null,
            10,
            Set.of(ITEM, OTHER_ITEM),
            Set.of(),
            Set.of(),
            null,
            null,
            null,
            true));

    assertThat(campaign.details().menuItemIds()).containsExactlyInAnyOrder(ITEM, OTHER_ITEM);
    assertThat(campaign.details().locationIds()).isEmpty();
    assertThat(campaign.details().daysOfWeek()).isEmpty();
  }

  @Test
  void archiveAndRestore_bringItBackPaused_andArchivedCampaignsCannotChange() {
    LoyaltyCampaign campaign =
        LoyaltyCampaign.create(details(Campaign.Type.FIRST_ORDER, null, 25), STAFF);

    campaign.archive(NOW);

    assertThat(campaign.getArchivedAt()).contains(NOW);
    assertThatThrownBy(() -> campaign.update(details(Campaign.Type.FIRST_ORDER, null, 5)))
        .isInstanceOf(IllegalStateException.class);
    campaign.restore();
    assertThat(campaign.isArchived()).isFalse();
    assertThat(campaign.details().active()).isFalse();
  }

  private static LoyaltyCampaign.Details details(
      Campaign.Type type, BigDecimal multiplier, Integer bonus) {
    return new LoyaltyCampaign.Details(
        TestData.title(),
        null,
        type,
        multiplier,
        bonus,
        Set.of(ITEM),
        Set.of(DOWNTOWN),
        Set.of(DayOfWeek.MONDAY),
        null,
        null,
        null,
        true);
  }
}
