package dev.manish.dishpatch.loyalty.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.manish.dishpatch.loyalty.domain.LedgerEntry.Source;
import dev.manish.dishpatch.loyalty.domain.LedgerEntry.Type;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Table-driven checks of ledger postings, entry types and the rows built from them. */
class LedgerPostingTest {

  private static final UUID MEMBER = UUID.randomUUID();
  private static final UUID SOURCE = UUID.randomUUID();

  @ParameterizedTest(name = "{0}: -5 {1}, +5 {2}, 0 never")
  @CsvSource(
      textBlock =
          """
          # type, allows -5, allows +5, moves lifetime, activity, qualifying
          EARN,            false, true,  true,  true,  true
          CAMPAIGN_BONUS,  false, true,  true,  true,  true
          SIGNUP_BONUS,    false, true,  true,  true,  false
          BIRTHDAY_BONUS,  false, true,  true,  true,  true
          REDEEM,          true,  false, false, true,  false
          REDEEM_REVERSAL, false, true,  false, false, false
          EARN_REVERSAL,   true,  false, true,  false, true
          SIGNUP_BONUS_REVERSAL, true, false, true, false, false
          ADJUSTMENT,      true,  true,  true,  true,  false
          EXPIRY,          true,  false, false, false, false
          OWED_RECOVERY,   true,  false, true,  false, true
          """)
  void type_statesItsSignAndWhatElseItMoves(
      Type type,
      boolean allowsNegative,
      boolean allowsPositive,
      boolean movesLifetime,
      boolean activity,
      boolean qualifying) {
    assertThat(type.allows(-5)).isEqualTo(allowsNegative);
    assertThat(type.allows(5)).isEqualTo(allowsPositive);
    assertThat(type.allows(0)).isFalse();
    assertThat(type.movesLifetime()).isEqualTo(movesLifetime);
    assertThat(type.isActivity()).isEqualTo(activity);
    assertThat(type.isQualifying()).isEqualTo(qualifying);
  }

  @Test
  void withMethods_setEachLinkAndText_andTheRowCopiesThem() {
    UUID order = UUID.randomUUID();
    UUID campaign = UUID.randomUUID();
    UUID reward = UUID.randomUUID();
    UUID reversed = UUID.randomUUID();
    UUID staff = UUID.randomUUID();
    LedgerPosting posting =
        LedgerPosting.of(MEMBER, Type.ADJUSTMENT, -40, Source.ADJUSTMENT, SOURCE)
            .withKey("second")
            .withOrder(order)
            .withCampaign(campaign)
            .withReward(reward)
            .reversing(reversed)
            .withReason("Goodwill", "Called about a late order")
            .by(staff);

    LedgerEntry entry = LedgerEntry.record(posting, 60);

    assertThat(entry.getMemberId()).isEqualTo(MEMBER);
    assertThat(entry.getType()).isEqualTo(Type.ADJUSTMENT);
    assertThat(entry.getPoints()).isEqualTo(-40);
    assertThat(entry.getBalanceAfter()).isEqualTo(60);
    assertThat(entry.key())
        .isEqualTo(posting.key())
        .isEqualTo(new LedgerPosting.Key(Source.ADJUSTMENT, SOURCE, Type.ADJUSTMENT, "second"));
    assertThat(entry.getOrderId()).contains(order);
    assertThat(entry.getCampaignId()).contains(campaign);
    assertThat(entry.getRewardId()).contains(reward);
    assertThat(entry.getReversesEntryId()).contains(reversed);
    assertThat(entry.getReason()).contains("Goodwill");
    assertThat(entry.getInternalNote()).contains("Called about a late order");
    assertThat(entry.getCreatedBy()).contains(staff);
  }

  @Test
  void of_leavesTheKeyEmptyAndTheLinksUnset() {
    LedgerEntry entry =
        LedgerEntry.record(LedgerPosting.of(MEMBER, Type.EARN, 25, Source.ORDER, SOURCE), 25);

    assertThat(entry.key().sourceKey()).isEmpty();
    assertThat(entry.getOrderId()).isEmpty();
    assertThat(entry.getCampaignId()).isEmpty();
    assertThat(entry.getRewardId()).isEmpty();
    assertThat(entry.getReversesEntryId()).isEmpty();
    assertThat(entry.getReason()).isEmpty();
    assertThat(entry.getInternalNote()).isEmpty();
    assertThat(entry.getCreatedBy()).isEmpty();
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      textBlock =
          """
          # case, type, points, key length, reason length (-1: none; 0: blank), note length
          zero points,      ADJUSTMENT, 0,   0,   -1,  0
          earn below zero,  EARN,       -1,  0,   -1,  0
          redeem above zero,REDEEM,     1,   0,   -1,  0
          key too long,     EARN,       1,   201, -1,  0
          blank reason,     EARN,       1,   0,   0,   0
          reason too long,  EARN,       1,   0,   256, 0
          note too long,    EARN,       1,   0,   -1,  1001
          """)
  void create_refusesPointsThatDoNotFitTheTypeAndTextsThatDoNotFit(
      String name, Type type, int points, int keyLength, int reasonLength, int noteLength) {
    String reason = reasonLength < 0 ? null : reasonLength == 0 ? " " : "r".repeat(reasonLength);

    assertThatThrownBy(() ->
            new LedgerPosting(
                MEMBER,
                type,
                points,
                Source.ORDER,
                SOURCE,
                "k".repeat(keyLength),
                null,
                null,
                null,
                null,
                reason,
                "n".repeat(noteLength),
                null))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void record_refusesNegativeBalances() {
    LedgerPosting posting = LedgerPosting.of(MEMBER, Type.REDEEM, -10, Source.ORDER, SOURCE);

    assertThatThrownBy(() -> LedgerEntry.record(posting, -1))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @ParameterizedTest(name = "{0} points with multiplier {1} is refused")
  @CsvSource({"-1, 1", "0, 0.99", "0, 10.01"})
  void tierCreate_refusesThresholdsAndMultipliersOutOfRange(int minPoints, BigDecimal multiplier) {
    assertThatThrownBy(() -> LoyaltyTier.create("Gold", minPoints, multiplier, null))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
